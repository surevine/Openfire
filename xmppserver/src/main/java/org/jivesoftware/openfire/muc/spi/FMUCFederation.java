/*
 * Copyright (C) 2026 Ignite Realtime Foundation. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jivesoftware.openfire.muc.spi;

import org.xmpp.packet.JID;
import org.xmpp.packet.Packet;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The relationship between the local room and one other room over one FMUC link: the role of the local room, the
 * phase of the federation, and the bookkeeping of probes, retries and deadlines.
 *
 * An instance performs no I/O and reads no clock. Its methods are told the current time and return what must be done
 * (see {@link Action}); the caller does it. An instance holds serialisable values only, so that it can later be shared
 * between cluster nodes.
 *
 * Instances are not thread safe: they are to be used while holding the lock of the room that they belong to.
 *
 * @author Matthew Vivian
 */
final class FMUCFederation implements Serializable
{
    private static final long serialVersionUID = 1L;

    /**
     * The role of the local room in a federation.
     */
    enum Role
    {
        /**
         * The local room asked the peer to federate.
         */
        JOINING,

        /**
         * The peer asked the local room to federate.
         */
        JOINED
    }

    /**
     * The phase of a federation.
     */
    enum Phase
    {
        /**
         * There is no federation, and none is being established.
         */
        NOT_FEDERATED,

        /**
         * Joining side only: a join request has been sent and its answer is awaited.
         */
        JOINING,

        /**
         * The join completed and nothing has gone wrong since.
         */
        FEDERATED,

        /**
         * Joining side only: federation is wanted and there is none. A retry is scheduled.
         */
        WAITING,

        /**
         * Joined side only: a failure has been seen. Nothing is sent to the peer, which is expected to join again.
         */
        INTERRUPTED
    }

    /**
     * What is known about the link that carries a federation.
     */
    enum Link
    {
        /**
         * The peer has confirmed everything that was sent to it.
         */
        CONFIRMED,

        /**
         * Something was sent to the peer that it has not yet confirmed.
         */
        CONFIRMING,

        /**
         * A failure was seen and the peer has not answered since. Used only with hold and repeat.
         */
        UNCONFIRMED
    }

    /**
     * Something that the caller must do as the result of an event.
     */
    sealed interface Action permits Send, SendProbe, JoinTimedOut, RetryJoin, Interrupted, Lost {}

    /**
     * Send this stanza to the peer.
     *
     * @param stanzaXml the stanza, as XML.
     */
    record Send(String stanzaXml) implements Action {}

    /**
     * Send a probe with this identifier to the peer.
     *
     * @param id the stanza identifier of the probe.
     */
    record SendProbe(String id) implements Action {}

    /**
     * No complete answer to the join request arrived within the join timeout.
     */
    record JoinTimedOut() implements Action {}

    /**
     * The retry is due: send a new join request.
     */
    record RetryJoin() implements Action {}

    /**
     * The federation is interrupted: stop sending to the peer, and keep its occupants listed.
     *
     * @param cause the reason for the interruption.
     */
    record Interrupted(String cause) implements Action {}

    /**
     * The link timeout passed without the federation being re-established: remove the occupants of the peer.
     *
     * @param cause the reason for the loss.
     */
    record Lost(String cause) implements Action {}

    private final JID peer;
    private final Role role;

    private Phase phase = Phase.NOT_FEDERATED;
    private Link link = Link.CONFIRMED;
    private String lastCause;
    private Instant lastReceived;
    private Instant lastConfirmed;
    private Instant latestStamp;

    /**
     * When the local room first asked to join the peer (joining side), or null when it never did.
     */
    private Instant firstAttempt;

    /**
     * When the join that is in progress times out (joining side, Joining only).
     */
    private Instant joinDeadline;

    /**
     * When the next join request is due (joining side, Waiting only).
     */
    private Instant nextAttempt;

    /**
     * The interval that was used for the last retry, or null when the next failure is the first since the federation
     * was last established.
     */
    private Duration retryInterval;

    /**
     * When the occupants of the peer are removed, unless a join completes first.
     */
    private Instant linkDeadline;

    /**
     * Whether the link deadline was already moved once to give a peer that joined again the join timeout to show that
     * the answer reached it (see {@link #rejoined(Instant, FMUCSettings)}).
     */
    private boolean linkDeadlineGraced;

    /**
     * The real addresses of the occupants known through the peer that await confirmation after the peer joined again
     * with the first-join marker (R15).
     */
    private final HashSet<JID> awaitingConfirmation = new HashSet<>();

    /**
     * When the occupants that still await confirmation are removed, unless the peer's first message, subject change or
     * probe arrives first (R15).
     */
    private Instant confirmationDeadline;

    /**
     * The identifier of the probe that awaits its answer, or null when none does (R54).
     */
    private String pendingProbeId;

    /**
     * When the probe that awaits its answer was sent, or null when none does.
     */
    private Instant pendingProbeSentAt;

    /**
     * When the first stanza was sent that no probe covers yet: one sent after the last probe was sent, or after the
     * federation was last established. Null when there is none. A probe is due once the confirmation delay has passed
     * since then (R54).
     */
    private Instant firstUncoveredSentAt;

    // --- Hold and repeat (R73 to R75). Nothing below is used while the layer is switched off. ---------------------

    /**
     * A copy of a stanza that was sent to the peer and is not yet confirmed (R73).
     *
     * @param sequence the position of the stanza in the order in which stanzas were first sent; never reused.
     * @param stanzaXml the stanza as it was sent, as XML.
     * @param failuresWhenSent the number of failures that had been seen when the stanza was last sent. A probe answer
     *                         confirms the stanza only while no further failure has been seen.
     */
    record Held(long sequence, String stanzaXml, long failuresWhenSent) implements Serializable {}

    /**
     * The stanzas that were sent, or are waiting to be sent again, and that no answered probe has confirmed, in the
     * order in which they were first sent.
     */
    private final ArrayList<Held> held = new ArrayList<>();

    /**
     * The sequence number that the next held stanza gets.
     */
    private long nextSequence;

    /**
     * The number of failures of the link that were seen while the federation was Federated, since it was created.
     */
    private long failureCount;

    /**
     * The sequence number of the last stanza sent before the probe that awaits its answer, or -1 when none was.
     */
    private long pendingProbeCovers = -1;

    /**
     * The number of failures that had been seen when the probe that awaits its answer was sent.
     */
    private long pendingProbeFailures;

    /**
     * The highest sequence number of a stanza whose copy was dropped, while the link worked, because more stanzas
     * were held than the maximum; -1 when every unconfirmed stanza still has its copy. While a copy is missing, a
     * repeat could not recover everything, so a failure interrupts the federation as without the layer.
     */
    private long highestDroppedSequence = -1;

    /**
     * While the link is Unconfirmed: when the held stanzas are discarded and the federation is given up, unless a
     * probe is answered first (R74). Null otherwise.
     */
    private Instant unconfirmedDeadline;

    /**
     * While the link is Unconfirmed: the interval until the next probe, which doubles up to the maximum retry
     * interval after each probe (R74). Null otherwise.
     */
    private Duration unconfirmedProbeInterval;

    /**
     * While the link is Unconfirmed: when the next probe is due. Null otherwise.
     */
    private Instant nextUnconfirmedProbe;

    /**
     * While the link is Unconfirmed: the probes that may still be answered, by identifier, with the time each was
     * sent. An answer to any of them within the probe timeout shows that the peer can be reached again (R75).
     */
    private final LinkedHashMap<String, Instant> unconfirmedProbes = new LinkedHashMap<>();

    /**
     * While the link is Unconfirmed: true once more stanzas were held than the maximum. The copies were discarded,
     * nothing more is held, and the federation is given up at the next tick (R74).
     */
    private boolean heldOverflowed;

    /**
     * The total length, in characters, of the XML of the held stanzas.
     */
    private long heldCharacters;

    /**
     * The largest total length, in characters, of the XML that one federation holds for repeating, whatever the
     * number of stanzas: about 8 MB of memory. Beyond it, held stanzas are treated as beyond the maximum number (R74).
     */
    static final long MAX_HELD_CHARACTERS = 4_000_000L;

    /**
     * Creates a federation that is not federated.
     *
     * @param peer the address of the other room.
     * @param role the role of the local room in the federation.
     */
    FMUCFederation(JID peer, Role role) {
        this.peer = peer;
        this.role = role;
    }

    /**
     * Returns the address of the other room.
     *
     * @return the address of the peer.
     */
    JID getPeer() {
        return peer;
    }

    /**
     * Returns the role of the local room in this federation.
     *
     * @return the role of the local room.
     */
    Role getRole() {
        return role;
    }

    /**
     * Returns the phase of this federation.
     *
     * @return the phase.
     */
    Phase getPhase() {
        return phase;
    }

    /**
     * Returns what is known about the link.
     *
     * @return the state of the link.
     */
    Link getLink() {
        return link;
    }

    /**
     * Returns the cause of the last change of phase.
     *
     * @return the cause, or null when the phase never changed.
     */
    String getLastCause() {
        return lastCause;
    }

    /**
     * Returns the time at which anything was last received from the peer.
     *
     * @return the time, or null when nothing was received.
     */
    Instant getLastReceived() {
        return lastReceived;
    }

    /**
     * Returns the time at which the peer last confirmed the link: the time at which an answered probe was sent, or
     * the time at which a join completed.
     *
     * @return the time, or null when the peer never confirmed.
     */
    Instant getLastConfirmed() {
        return lastConfirmed;
    }

    /**
     * Returns the latest timestamp that the peer put on a presence or on a message that is not a subject change.
     *
     * @return the timestamp, or null when none was received.
     */
    Instant getLatestStamp() {
        return latestStamp;
    }

    /**
     * Returns the time at which the local room first asked to join the peer (R63).
     *
     * @return the time, or null when it never did.
     */
    Instant getFirstAttempt() {
        return firstAttempt;
    }

    /**
     * Returns the time at which the next join request is due.
     *
     * @return the time, or null when no attempt is scheduled.
     */
    Instant getNextAttempt() {
        return nextAttempt;
    }

    /**
     * Returns the time at which the occupants of the peer are removed, unless a join completes first.
     *
     * @return the time, or null when no such deadline is set.
     */
    Instant getLinkDeadline() {
        return linkDeadline;
    }

    /**
     * Returns the number of stanzas that are held for repeating. Always zero without hold and repeat.
     *
     * @return the number of held stanzas.
     */
    int getHeldCount() {
        return held.size();
    }

    /**
     * Discards every held stanza and forgets the stanzas whose copies were dropped: what was sent before is no longer
     * to be repeated, because the federation ended or is re-established by a join.
     */
    private void discardHeld() {
        held.clear();
        heldCharacters = 0;
        highestDroppedSequence = -1;
    }

    /**
     * Keeps a copy of a stanza that is sent, or is to be sent, to the peer.
     *
     * @param xml the stanza, as XML.
     */
    private void hold(String xml) {
        held.add(new Held(nextSequence++, xml, failureCount));
        heldCharacters += xml.length();
    }

    /**
     * Returns whether more is held than the limits allow: more stanzas than the maximum, or more characters than
     * {@link #MAX_HELD_CHARACTERS}.
     *
     * @param s the settings.
     * @return true when the held stanzas exceed a limit.
     */
    private boolean heldBeyondLimits(FMUCSettings s) {
        return held.size() > s.maxUnconfirmed() || heldCharacters > MAX_HELD_CHARACTERS;
    }

    /**
     * Ends every part of hold and repeat: the held stanzas are discarded and a link that was Unconfirmed awaits
     * confirmation like any other. Without the layer there is nothing to end.
     */
    private void resetHoldAndRepeat() {
        discardHeld();
        leaveUnconfirmed();
        if (link == Link.UNCONFIRMED) {
            link = Link.CONFIRMING;
        }
    }

    /**
     * Forgets the bookkeeping of an Unconfirmed link: its deadline, its probes and their schedule.
     */
    private void leaveUnconfirmed() {
        unconfirmedDeadline = null;
        unconfirmedProbeInterval = null;
        nextUnconfirmedProbe = null;
        unconfirmedProbes.clear();
        heldOverflowed = false;
    }

    /**
     * Returns whether any deadline is set, so that the federation needs to be told the time.
     *
     * A Federated federation always has one: its link is probed when it has been idle for the probe interval (R58).
     *
     * @return true when the federation is Federated, or a join, retry, link or confirmation deadline is set.
     */
    boolean hasDeadline() {
        return phase == Phase.FEDERATED || joinDeadline != null || nextAttempt != null || linkDeadline != null || confirmationDeadline != null;
    }

    /**
     * Returns whether a probe with the given identifier awaits its answer.
     *
     * @param id a stanza identifier.
     * @return true when a probe with that identifier was sent, has not been answered, and has not timed out; with hold
     * and repeat, also any probe that may still be answered while the link is Unconfirmed.
     */
    boolean isProbePending(String id) {
        return (pendingProbeId != null && pendingProbeId.equals(id)) || (id != null && unconfirmedProbes.containsKey(id));
    }

    /**
     * Clears the bookkeeping of probes: no probe awaits an answer and no stanza awaits a probe.
     */
    private void clearProbes() {
        pendingProbeId = null;
        pendingProbeSentAt = null;
        pendingProbeCovers = -1;
        firstUncoveredSentAt = null;
    }

    /**
     * Clears the link deadline: the occupants of the peer were removed for another reason (a refusal), so there is
     * nothing left to remove when the link timeout passes.
     */
    void clearLinkDeadline() {
        linkDeadline = null;
        linkDeadlineGraced = false;
    }

    /**
     * Records that a join request was sent: the phase becomes Joining and the join deadline is set.
     *
     * @param now the current time.
     * @param s the settings.
     */
    void joinRequested(Instant now, FMUCSettings s) {
        if (firstAttempt == null) {
            firstAttempt = now;
        }
        phase = Phase.JOINING;
        joinDeadline = now.plus(s.joinTimeout());
        nextAttempt = null;
        clearProbes();
        resetHoldAndRepeat();
    }

    /**
     * Records that a join completed: the phase becomes Federated, the link Confirmed, the retry interval is reset and
     * the link deadline is cleared. Sets the time last confirmed to now.
     *
     * @param now the current time.
     * @return the time last confirmed as it was before this call, or null when there was none.
     */
    Instant joinCompleted(Instant now) {
        final Instant before = lastConfirmed;
        phase = Phase.FEDERATED;
        link = Link.CONFIRMED;
        retryInterval = null;
        joinDeadline = null;
        nextAttempt = null;
        linkDeadline = null;
        linkDeadlineGraced = false;
        lastConfirmed = now;
        clearProbes();
        resetHoldAndRepeat();
        return before;
    }

    /**
     * Joined side only: records that the peer joined again after this federation was interrupted, or while it was
     * Federated (R15). The phase becomes Federated, as {@link #joinCompleted(Instant)} makes it, but a link deadline
     * that a failure set is kept: that the peer's request arrived shows only that the link works towards this room. The
     * deadline is cleared once the peer shows that the answer reached it ({@link #peerActive()}, or an answered probe);
     * if it passes first, the federation is lost as if the peer had not joined again (R59). The peer has at least the
     * join timeout from its request to show it, as it has to receive the answer, so that a slow answer sent just before
     * the deadline does not lose the federation it re-establishes. That grace is given once for each deadline, so that
     * a peer that retries more often than the join timeout cannot keep its occupants listed.
     *
     * @param now the current time.
     * @param s the settings.
     */
    void rejoined(Instant now, FMUCSettings s) {
        final Instant keep = linkDeadline;
        final boolean graced = linkDeadlineGraced;
        joinCompleted(now);
        if (keep == null) {
            return;
        }
        final Instant withGrace = later(keep, now.plus(s.joinTimeout()));
        linkDeadline = graced ? keep : withGrace;
        linkDeadlineGraced = graced || !withGrace.equals(keep);
    }

    private static Instant later(Instant one, Instant other) {
        return one.isAfter(other) ? one : other;
    }

    /**
     * Records that the peer sent something that it sends only once it has the answer to its join request (a presence,
     * message or subject change other than a join request, or a probe): a link deadline kept by
     * {@link #rejoined(Instant)} is cleared.
     */
    void peerActive() {
        if (phase == Phase.FEDERATED) {
            linkDeadline = null;
            linkDeadlineGraced = false;
        }
    }

    /**
     * Records that a join attempt failed: the phase becomes Waiting and the next attempt is scheduled.
     *
     * @param cause the reason for the failure.
     * @param now the current time.
     * @param s the settings.
     */
    void joinFailed(String cause, Instant now, FMUCSettings s) {
        lastCause = cause;
        phase = Phase.WAITING;
        joinDeadline = null;
        if (retryInterval == null) {
            retryInterval = firstRetryInterval(s);
        } else {
            final Duration doubled = retryInterval.multipliedBy(2);
            retryInterval = doubled.compareTo(s.retryMax()) > 0 ? s.retryMax() : doubled;
        }
        nextAttempt = now.plus(retryInterval);
    }

    /**
     * Returns the interval before the first retry after a federation was last established: the initial retry interval,
     * but no longer than the maximum (R14).
     *
     * @param s the settings.
     * @return the interval.
     */
    private static Duration firstRetryInterval(FMUCSettings s) {
        return s.retryInitial().compareTo(s.retryMax()) > 0 ? s.retryMax() : s.retryInitial();
    }

    /**
     * Records that the federation ended: the phase becomes Waiting (when a retry is wanted) or Not federated.
     *
     * @param cause the reason for the end.
     * @param retry true when the local room is to join again.
     * @param keepOccupants true when the occupants of the peer stay listed, in which case the link deadline is set.
     * @param now the current time.
     * @param s the settings.
     */
    void ended(String cause, boolean retry, boolean keepOccupants, Instant now, FMUCSettings s) {
        lastCause = cause;
        joinDeadline = null;
        clearConfirmation();
        clearProbes();
        resetHoldAndRepeat();
        if (retry && role == Role.JOINING) {
            phase = Phase.WAITING;
            retryInterval = firstRetryInterval(s);
            nextAttempt = now.plus(retryInterval);
        } else {
            phase = Phase.NOT_FEDERATED;
            retryInterval = null;
            nextAttempt = null;
        }
        if (keepOccupants) {
            if (linkDeadline == null) {
                linkDeadline = now.plus(s.linkTimeout());
                linkDeadlineGraced = false;
            }
        } else {
            linkDeadline = null;
            linkDeadlineGraced = false;
        }
    }

    /**
     * Decides what to do with a stanza that the local room wants to send to the peer.
     *
     * While Federated the stanza is sent, and the link awaits confirmation: a probe follows once the confirmation delay
     * has passed since the first stanza that no probe covers (R54). Otherwise nothing is sent (R56), and nothing is
     * kept for sending again.
     *
     * With hold and repeat, a copy of the stanza is also kept until a probe sent after it is answered with no failure
     * in between (R73). When that holds more than the limits allow (the maximum number of stanzas, or
     * {@link #MAX_HELD_CHARACTERS}), the copies of the oldest are dropped: those stanzas were sent, but can no longer be
     * repeated, so a failure before they are confirmed interrupts the federation as without the layer.
     *
     * While the link is Unconfirmed (only with hold and repeat) nothing is sent: the stanza is held with the
     * unconfirmed ones (R74). When that holds more than the limits allow, every copy is discarded, nothing
     * more is held, and the next tick gives the federation up.
     *
     * @param stanza the stanza.
     * @param now the current time.
     * @param s the settings.
     * @return the actions to carry out: a Send while federated and not Unconfirmed, otherwise nothing.
     */
    List<Action> stanzaToSend(Packet stanza, Instant now, FMUCSettings s) {
        if (phase != Phase.FEDERATED) {
            return List.of();
        }
        final String xml = stanza.toXML();
        if (link == Link.UNCONFIRMED) {
            if (s.holdAndRepeat() && !heldOverflowed) {
                hold(xml);
                if (heldBeyondLimits(s)) {
                    held.clear();
                    heldCharacters = 0;
                    heldOverflowed = true;
                    unconfirmedDeadline = now;
                }
            }
            return List.of();
        }
        if (s.holdAndRepeat()) {
            hold(xml);
            while (!held.isEmpty() && heldBeyondLimits(s)) {
                final Held dropped = held.remove(0);
                heldCharacters -= dropped.stanzaXml().length();
                highestDroppedSequence = dropped.sequence();
            }
        }
        if (firstUncoveredSentAt == null) {
            firstUncoveredSentAt = now;
        }
        link = Link.CONFIRMING;
        return List.of(new Send(xml));
    }

    /**
     * Records that something was received from the peer.
     *
     * @param now the current time.
     * @param stampOrNull the timestamp that the peer put on a presence or on a message that is not a subject change,
     *                    or null.
     */
    void received(Instant now, Instant stampOrNull) {
        lastReceived = now;
        // A timestamp more than the minute of R49 ahead of this server's clock is not kept: it would stay the latest for
        // good, and every later join would ask for history since a time that has not come (R62).
        if (stampOrNull != null && !stampOrNull.isAfter(now.plus(FMUCHandler.MAX_CLOCK_AHEAD))
            && (latestStamp == null || stampOrNull.isAfter(latestStamp))) {
            latestStamp = stampOrNull;
        }
    }

    /**
     * Records that the peer answered a probe. The time last confirmed becomes the time at which that probe was sent.
     * An answer with an unknown identifier, or one that arrives after the probe timed out, is ignored.
     *
     * The answer is also something received from the peer, so the idle count starts again (R58). The link stays
     * awaiting confirmation when stanzas were sent after the probe; the next probe covers them.
     *
     * @param id the stanza identifier of the answer.
     * @param now the current time.
     * @param s the settings.
     * With hold and repeat, the answer confirms the held stanzas that were sent before the probe, provided no failure
     * was seen between sending them and this answer (R73): their copies are discarded. An answer while the link is
     * Unconfirmed shows that the peer can be reached again (R75): see {@link #repeat(Instant)}.
     *
     * @return the actions to carry out: with hold and repeat, the held stanzas to send again; otherwise nothing.
     */
    List<Action> probeAnswered(String id, Instant now, FMUCSettings s) {
        if (link == Link.UNCONFIRMED && id != null && unconfirmedProbes.containsKey(id)) {
            final Instant sentAt = unconfirmedProbes.get(id);
            if (!s.holdAndRepeat() || heldOverflowed || !now.isBefore(sentAt.plus(s.probeTimeout()))) {
                // Too late (R54), or the federation is to be given up at the next tick (R74).
                unconfirmedProbes.remove(id);
                return List.of();
            }
            return repeat(now);
        }
        if (pendingProbeId == null || !pendingProbeId.equals(id)) {
            return List.of();
        }
        lastReceived = now;
        // The link works both ways: a deadline kept after the peer joined again is no longer needed.
        linkDeadline = null;
        linkDeadlineGraced = false;
        if (pendingProbeFailures == failureCount) {
            lastConfirmed = pendingProbeSentAt;
            confirmHeld(pendingProbeCovers);
            // Any outage is over: what was repeated after it is confirmed.
            unconfirmedDeadline = null;
            unconfirmedProbeInterval = null;
        }
        pendingProbeId = null;
        pendingProbeSentAt = null;
        pendingProbeCovers = -1;
        link = firstUncoveredSentAt == null && held.isEmpty() ? Link.CONFIRMED : Link.CONFIRMING;
        return List.of();
    }

    /**
     * Repeats what is held, after a probe was answered while the link was Unconfirmed (R75): every held stanza is sent
     * again, in the order in which it was first sent, and stays held until a probe sent after this repeat is answered
     * with no failure in between (R73). The link awaits confirmation again, so that such a probe follows after the
     * confirmation delay. No join takes place; the receiver's rules (R18, R28, R33) make the repeats harmless.
     *
     * The time last confirmed is not changed: the answer confirms nothing that was sent before it, since a failure was
     * seen in between.
     *
     * @param now the current time.
     * @return a Send for each held stanza, in order.
     */
    private List<Action> repeat(Instant now) {
        lastReceived = now;
        // The link works both ways: a deadline kept after the peer joined again is no longer needed.
        linkDeadline = null;
        linkDeadlineGraced = false;
        // The deadline and the interval between probes of the outage are kept until a probe sent after this repeat
        // confirms it, so that a further failure before then does not start the outage again (R59).
        unconfirmedProbes.clear();
        nextUnconfirmedProbe = null;
        heldOverflowed = false;
        clearProbes();
        if (held.isEmpty()) {
            leaveUnconfirmed();
            link = Link.CONFIRMED;
            return List.of();
        }
        final List<Action> actions = new ArrayList<>(held.size());
        for (int i = 0; i < held.size(); i++) {
            final Held copy = held.get(i);
            held.set(i, new Held(copy.sequence(), copy.stanzaXml(), failureCount));
            actions.add(new Send(copy.stanzaXml()));
        }
        firstUncoveredSentAt = now;
        link = Link.CONFIRMING;
        return actions;
    }

    /**
     * Records that the stanzas of a repeat could not all be sent again (R75): the federation is interrupted as by a
     * failure without the layer (R56), so that a join repairs it, and the held stanzas are discarded. Without this, a
     * stanza that was never sent again would be confirmed by the next answered probe.
     *
     * @param cause the reason.
     * @param now the current time.
     * @param s the settings.
     * @return the Interrupted action, or nothing when the federation is not Federated.
     */
    List<Action> repeatFailed(String cause, Instant now, FMUCSettings s) {
        if (phase != Phase.FEDERATED) {
            return List.of();
        }
        return interrupt(cause, now, s);
    }

    /**
     * Discards the copies of the held stanzas that an answered probe confirms: those sent before the probe and not
     * since a failure (R73).
     *
     * @param covers the sequence number of the last stanza sent before the probe.
     */
    private void confirmHeld(long covers) {
        held.removeIf(h -> h.sequence() <= covers && h.failuresWhenSent() == failureCount);
        heldCharacters = held.stream().mapToLong(h -> h.stanzaXml().length()).sum();
        if (highestDroppedSequence <= covers) {
            highestDroppedSequence = -1;
        }
    }

    /**
     * Records a failure of the link (R55). A Federated federation is interrupted (R56): the joining side becomes
     * Waiting and joins again after the initial retry interval, the joined side becomes Interrupted and waits to be
     * joined. The link deadline is set, so that the peer's occupants stay listed until the link timeout has passed
     * since this failure (R57, R59). A failure in any other phase changes nothing: in particular a further failure of
     * the same outage does not move the link deadline.
     *
     * With hold and repeat, a failure does not interrupt the federation at once (R74): the link becomes Unconfirmed,
     * the held stanzas are kept, nothing but probes is sent, at intervals that double from the initial retry interval
     * to the maximum, and the federation is given up when the link timeout has passed since this failure. A further
     * failure while the link is Unconfirmed changes nothing, but means that a probe sent before it confirms nothing.
     * Should a copy of an unconfirmed stanza have been dropped (more were sent than the maximum before a probe
     * confirmed them), a repeat could not recover it, and the federation is interrupted as without the layer.
     *
     * @param cause the reason for the failure.
     * @param now the current time.
     * @param s the settings.
     * @return the actions to carry out: Interrupted when the federation was Federated and is interrupted, otherwise
     * nothing.
     */
    List<Action> failure(String cause, Instant now, FMUCSettings s) {
        if (phase != Phase.FEDERATED) {
            return List.of();
        }
        failureCount++;
        // A link deadline is set only on a joined side whose peer joined again and has not yet shown that the answer
        // reached it: the outage that set it is still being counted (R59), so the failure is not given a new link
        // timeout as an Unconfirmed link.
        if (!s.holdAndRepeat() || highestDroppedSequence >= 0 || linkDeadline != null) {
            return interrupt(cause, now, s);
        }
        if (link == Link.UNCONFIRMED) {
            return List.of();
        }
        lastCause = cause;
        link = Link.UNCONFIRMED;
        // An outage is counted from its first failure (R59): a failure after a repeat that no probe has yet confirmed
        // keeps the deadline and the interval between probes that the outage had reached.
        if (unconfirmedDeadline == null) {
            unconfirmedDeadline = now.plus(s.linkTimeout());
            unconfirmedProbeInterval = firstRetryInterval(s);
        }
        nextUnconfirmedProbe = now.plus(unconfirmedProbeInterval);
        if (pendingProbeId != null) {
            // An answer to a probe that was sent before the failure shows that the peer can be reached again; it
            // confirms nothing, as a failure was seen since (R73, R75).
            unconfirmedProbes.put(pendingProbeId, pendingProbeSentAt);
        }
        clearProbes();
        return List.of();
    }

    /**
     * Interrupts a Federated federation (R56): see {@link #failure(String, Instant, FMUCSettings)}. Any held stanzas
     * are discarded: the federation is re-established by a join.
     *
     * @param cause the reason for the interruption.
     * @param now the current time.
     * @param s the settings.
     * @return the Interrupted action.
     */
    private List<Action> interrupt(String cause, Instant now, FMUCSettings s) {
        if (linkDeadline == null) {
            // With hold and repeat, an outage that began earlier keeps the time counted from its first failure (R59).
            linkDeadline = unconfirmedDeadline != null ? unconfirmedDeadline : now.plus(s.linkTimeout());
            linkDeadlineGraced = false;
        }
        clearProbes();
        resetHoldAndRepeat();
        lastCause = cause;
        if (role == Role.JOINING) {
            phase = Phase.WAITING;
            retryInterval = firstRetryInterval(s);
            nextAttempt = now.plus(retryInterval);
        } else {
            phase = Phase.INTERRUPTED;
        }
        return List.of(new Interrupted(cause));
    }

    /**
     * Acts on every deadline that has passed: the join timeout, the retry, the confirmation delay, the probe timeout,
     * the idle probe and the link timeout.
     *
     * A join that timed out leaves the federation Waiting. A retry that is due clears the scheduled attempt: the
     * caller sends a join request and calls {@link #joinRequested(Instant, FMUCSettings)}, or ends the federation.
     *
     * While Federated: a probe that was not answered within the probe timeout is a failure (R55); otherwise, when no
     * probe awaits its answer, a probe is due once the confirmation delay has passed since the first stanza that no
     * probe covers (R54), or once nothing has been received from the peer, nor confirmed by it, for the probe interval
     * (R58). The caller sends the probe; the federation records it as sent at this time.
     *
     * @param now the current time.
     * @param s the settings.
     * @return the actions to carry out.
     */
    List<Action> tick(Instant now, FMUCSettings s) {
        final List<Action> actions = new ArrayList<>();
        if (phase == Phase.FEDERATED && link == Link.UNCONFIRMED) {
            return tickUnconfirmed(now, s);
        }
        if (!s.holdAndRepeat() && !held.isEmpty()) {
            // Hold and repeat was switched off: nothing is kept for sending again.
            discardHeld();
        }
        if (phase == Phase.FEDERATED) {
            if (pendingProbeId != null) {
                if (!now.isBefore(pendingProbeSentAt.plus(s.probeTimeout()))) {
                    // The probe is no longer answerable, also once the link is Unconfirmed (R54).
                    clearProbes();
                    actions.addAll(failure("a probe was not answered within the probe timeout", now, s));
                }
            } else if (isProbeDue(now, s)) {
                actions.add(probe(now));
            }
        }
        if (phase == Phase.JOINING && joinDeadline != null && !now.isBefore(joinDeadline)) {
            actions.add(new JoinTimedOut());
            joinFailed("no complete answer within the join timeout", now, s);
        }
        if (phase == Phase.WAITING && nextAttempt != null && !now.isBefore(nextAttempt)) {
            nextAttempt = null;
            actions.add(new RetryJoin());
        }
        // A Federated joined side keeps a link deadline only after the peer joined again without yet showing that the
        // answer reached it (rejoined).
        if ((phase != Phase.FEDERATED || role == Role.JOINED) && linkDeadline != null && !now.isBefore(linkDeadline)) {
            linkDeadline = null;
            linkDeadlineGraced = false;
            final String cause = "the link timeout passed without the federation being re-established";
            if (role == Role.JOINED) {
                phase = Phase.NOT_FEDERATED;
                lastCause = cause;
                resetHoldAndRepeat();
            }
            actions.add(new Lost(cause));
        }
        return actions;
    }

    /**
     * Records that a server-to-server session with the peer's server closed (R58). A Federated federation for which no
     * probe awaits its answer probes the link at once, so that a peer whose server stopped or crashed is found out
     * without waiting for the probe interval. The probe awaits its answer as any other: unanswered within the probe
     * timeout it is a failure (R55), answered it confirms the link (R54). In any other phase nothing is done, and
     * neither while the link is Unconfirmed, as it is then probed on its own schedule (R74).
     *
     * @param now the current time.
     * @return the actions to carry out: a SendProbe, or nothing.
     */
    List<Action> serverSessionClosed(Instant now) {
        if (phase != Phase.FEDERATED || link == Link.UNCONFIRMED || pendingProbeId != null) {
            return List.of();
        }
        return List.of(probe(now));
    }

    /**
     * Records that a probe is sent now, covering everything sent before it, and returns the action that sends it.
     *
     * @param now the current time.
     * @return the SendProbe action.
     */
    private SendProbe probe(Instant now) {
        pendingProbeId = FMUCStanzas.PROBE_ID_PREFIX + UUID.randomUUID();
        pendingProbeSentAt = now;
        pendingProbeCovers = nextSequence - 1;
        pendingProbeFailures = failureCount;
        // The probe covers everything sent before it.
        firstUncoveredSentAt = null;
        return new SendProbe(pendingProbeId);
    }

    /**
     * Acts on the deadlines of a Federated federation whose link is Unconfirmed (R74). Without the layer, which was
     * switched off while the link was Unconfirmed, the federation is interrupted as by a failure without the layer
     * (R56). When the link timeout has passed since the failure, or more stanzas were held than the maximum, the held
     * stanzas are discarded and the federation is given up: it is interrupted and, as at the link timeout of R59, lost,
     * so that the caller removes the peer's occupants; the joining side then joins again after the initial retry
     * interval (R14). Otherwise a probe is sent when the next one is due, and the interval until the following one
     * doubles, up to the maximum retry interval.
     *
     * @param now the current time.
     * @param s the settings.
     * @return the actions to carry out.
     */
    private List<Action> tickUnconfirmed(Instant now, FMUCSettings s) {
        if (!s.holdAndRepeat()) {
            return interrupt("hold and repeat was switched off while the link was unconfirmed", now, s);
        }
        if (!now.isBefore(unconfirmedDeadline)) {
            final String cause = heldOverflowed
                ? "more stanzas were held than the maximum while the link was unconfirmed"
                : "the link was still unconfirmed when the link timeout passed";
            final List<Action> actions = new ArrayList<>(interrupt(cause, now, s));
            // The peer's occupants are removed now, as in R59, so no link deadline is left to remove them again.
            linkDeadline = null;
            linkDeadlineGraced = false;
            if (role == Role.JOINED) {
                phase = Phase.NOT_FEDERATED;
            }
            actions.add(new Lost(cause));
            return actions;
        }
        unconfirmedProbes.values().removeIf(sentAt -> !now.isBefore(sentAt.plus(s.probeTimeout())));
        if (now.isBefore(nextUnconfirmedProbe)) {
            return List.of();
        }
        final String id = FMUCStanzas.PROBE_ID_PREFIX + UUID.randomUUID();
        unconfirmedProbes.put(id, now);
        final Duration doubled = unconfirmedProbeInterval.multipliedBy(2);
        unconfirmedProbeInterval = doubled.compareTo(s.retryMax()) > 0 ? s.retryMax() : doubled;
        nextUnconfirmedProbe = now.plus(unconfirmedProbeInterval);
        return List.of(new SendProbe(id));
    }

    /**
     * Returns whether a probe is due, when none awaits its answer: the confirmation delay has passed since the first
     * stanza that no probe covers (R54), or nothing has been received from the peer, nor confirmed by it, for the probe
     * interval (R58).
     *
     * @param now the current time.
     * @param s the settings.
     * @return true when a probe is to be sent.
     */
    private boolean isProbeDue(Instant now, FMUCSettings s) {
        if (firstUncoveredSentAt != null && !now.isBefore(firstUncoveredSentAt.plus(s.confirmDelay()))) {
            return true;
        }
        Instant lastHeard = lastReceived;
        if (lastConfirmed != null && (lastHeard == null || lastConfirmed.isAfter(lastHeard))) {
            lastHeard = lastConfirmed;
        }
        return lastHeard != null && !now.isBefore(lastHeard.plus(s.probeInterval()));
    }

    // --- The first-join marker (R15) --------------------------------------------------------------------------------

    /**
     * Records that the peer joined again with the first-join marker, or was read as joining again (R15, R16): the
     * occupants known through it now await confirmation. The deadline for confirming them is the link timeout counted
     * from the failure that interrupted the federation or, when there was none, from this request; in either case it
     * leaves the peer at least the join timeout from this request to announce them again. A further request does not
     * move it.
     *
     * @param occupants the real addresses of the occupants known through the peer.
     * @param now the current time.
     * @param s the settings.
     */
    void resetRequested(Collection<JID> occupants, Instant now, FMUCSettings s) {
        awaitingConfirmation.clear();
        awaitingConfirmation.addAll(occupants);
        if (confirmationDeadline == null) {
            final Instant counted = linkDeadline != null ? linkDeadline : now.plus(s.linkTimeout());
            confirmationDeadline = later(counted, now.plus(s.joinTimeout()));
        }
    }

    /**
     * Returns whether an occupant known through the peer still awaits confirmation after a reset.
     *
     * @param occupant the real address of the occupant.
     * @return true when the occupant awaits confirmation.
     */
    boolean isAwaitingConfirmation(JID occupant) {
        return awaitingConfirmation.contains(occupant);
    }

    /**
     * Records that the peer announced an occupant again after a reset.
     *
     * @param occupant the real address of the occupant.
     */
    void confirmed(JID occupant) {
        awaitingConfirmation.remove(occupant);
    }

    /**
     * Returns whether a reset is in progress: the occupants that were not announced again have not yet been removed.
     *
     * @return true when a confirmation deadline is set.
     */
    boolean isConfirming() {
        return confirmationDeadline != null;
    }

    /**
     * Returns whether the deadline for confirming the occupants of a reset has passed.
     *
     * @param now the current time.
     * @return true when occupants that still await confirmation are to be removed.
     */
    boolean isConfirmationDue(Instant now) {
        return confirmationDeadline != null && !now.isBefore(confirmationDeadline);
    }

    /**
     * Ends a reset: returns the occupants that were not announced again, which the caller removes.
     *
     * @return the real addresses of the occupants that still awaited confirmation.
     */
    Set<JID> endConfirmation() {
        final Set<JID> result = new HashSet<>(awaitingConfirmation);
        clearConfirmation();
        return result;
    }

    private void clearConfirmation() {
        awaitingConfirmation.clear();
        confirmationDeadline = null;
    }
}
