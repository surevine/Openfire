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

import org.jivesoftware.openfire.muc.spi.FMUCFederation.Action;
import org.jivesoftware.openfire.muc.spi.FMUCFederation.Link;
import org.jivesoftware.openfire.muc.spi.FMUCFederation.Phase;
import org.jivesoftware.openfire.muc.spi.FMUCFederation.Role;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.xmpp.packet.JID;
import org.xmpp.packet.Message;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests of {@link FMUCFederation}: the state of one link between two rooms, as the state tables of the FMUC
 * profile describe it (doc/plans/2026-11-28-fmuc-federated-muc-rework.md, "The model"), and the deadlines of its
 * rules, with a clock that the test moves.
 *
 * A federation sends nothing itself: it is told the time and returns what must be done. Where a test lets time pass,
 * it calls tick once for every second, as the ticker of the service does, and does what the handler does with two of
 * the returned actions: a new join request is recorded when a retry is due, and a failed join is recorded when a join
 * timed out.
 *
 * Each test is tagged with the rule that it proves ("fmuc-R14") and with any other rule that it cannot pass without.
 * Tests of the hold-and-repeat layer also carry "fmuc-hold-and-repeat".
 *
 * @author Matthew Vivian
 */
public class FMUCFederationTest
{
    private static final JID PEER = new JID("orchard@rooms.north.example");
    private static final Instant T0 = Instant.parse("2026-11-28T10:00:00Z");

    /**
     * The defaults of the profile: join timeout 30 s, retry 5 s to 1 min, confirmation delay 5 s, probe interval 5 min,
     * probe timeout 30 s, link timeout 10 s, hold and repeat off. Tests read the durations from here rather than repeat
     * them, so that each states its rule in terms of the setting.
     */
    private static final FMUCSettings S = FMUCSettings.defaults();

    /**
     * The same, with hold and repeat switched on.
     */
    private static final FMUCSettings HOLD = new FMUCSettings(S.joinTimeout(), S.retryInitial(), S.retryMax(), S.confirmDelay(),
        S.probeInterval(), S.probeTimeout(), S.linkTimeout(), true, S.maxUnconfirmed());

    /**
     * Hold and repeat switched on, with the link timeout raised to two minutes, as a deployment on a link that drops
     * often may set it: long enough for several probes of an Unconfirmed link to fit within it.
     */
    private static final FMUCSettings HOLD_LONG_LINK_TIMEOUT = new FMUCSettings(S.joinTimeout(), S.retryInitial(), S.retryMax(), S.confirmDelay(),
        S.probeInterval(), S.probeTimeout(), Duration.ofMinutes(2), true, S.maxUnconfirmed());

    private Instant now = T0;

    /**
     * An action, with the time of the tick that returned it.
     */
    private record Timed(Instant at, Action action) {}

    private static Message stanza(String body) {
        final Message message = new Message();
        message.setType(Message.Type.groupchat);
        message.setFrom(new JID("harbour@talk.south.example/Ada"));
        message.setTo(PEER);
        message.setID("id-" + body);
        message.setBody(body);
        return message;
    }

    /**
     * Lets time pass, a second at a time, calling tick after each second and reacting as the handler does to a retry
     * that is due and to a join that timed out.
     */
    private List<Timed> elapse(FMUCFederation federation, Duration duration, FMUCSettings settings) {
        final List<Timed> result = new ArrayList<>();
        final Instant end = now.plus(duration);
        while (now.isBefore(end)) {
            now = now.plusSeconds(1);
            for (final Action action : federation.tick(now, settings)) {
                result.add(new Timed(now, action));
                if (action instanceof FMUCFederation.RetryJoin) {
                    federation.joinRequested(now, settings);
                } else if (action instanceof FMUCFederation.JoinTimedOut && federation.getPhase() == Phase.JOINING) {
                    federation.joinFailed("no complete answer within the join timeout", now, settings);
                }
            }
        }
        return result;
    }

    private static <A extends Action> List<Timed> of(List<Timed> actions, Class<A> type) {
        return actions.stream().filter(timed -> type.isInstance(timed.action())).collect(Collectors.toList());
    }

    private static List<Action> actionsOf(List<Action> actions, Class<? extends Action> type) {
        return actions.stream().filter(type::isInstance).collect(Collectors.toList());
    }

    /**
     * A federation in the Federated phase, as the joining node (a request was sent and its answer completed) or as the
     * joined node.
     */
    private FMUCFederation federated(Role role, FMUCSettings settings) {
        final FMUCFederation federation = new FMUCFederation(PEER, role);
        if (role == Role.JOINING) {
            federation.joinRequested(now, settings);
        }
        federation.joinCompleted(now);
        federation.received(now, null);
        return federation;
    }

    private long secondsSinceStart(Instant instant) {
        return Duration.between(T0, instant).toSeconds();
    }

    // --- The joining side: join, refusal, retry ---------------------------------------------------------------------

    @Test
    @Tag("fmuc-R6")
    public void testNewFederationIsNotFederatedAndHasNoDeadlines() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);

        assertAll(
            () -> assertEquals(PEER, federation.getPeer(), "a federation must know its peer"),
            () -> assertEquals(Role.JOINING, federation.getRole(), "a federation must know the role of the local room"),
            () -> assertEquals(Phase.NOT_FEDERATED, federation.getPhase(), "a new federation is not federated"),
            () -> assertNull(federation.getNextAttempt(), "a new federation has no attempt scheduled"),
            () -> assertNull(federation.getLinkDeadline(), "a new federation has no link deadline"),
            () -> assertNull(federation.getLastConfirmed(), "a new federation was never confirmed"),
            () -> assertTrue(federation.tick(T0.plusSeconds(3600), S).isEmpty(), "a federation that is not federated has no deadline to act on: an empty room sends nothing"));
    }

    @Test
    @Tag("fmuc-R7")
    public void testSendingAJoinRequestMakesTheFederationJoining() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);

        federation.joinRequested(now, S);

        assertEquals(Phase.JOINING, federation.getPhase(), "once a join request is sent the federation is Joining");
    }

    @Test
    @Tag("fmuc-R13")
    public void testJoinTimesOutWhenNoCompleteAnswerArrivesWithinTheJoinTimeout() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);

        final List<Timed> early = elapse(federation, S.joinTimeout().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);

        assertAll(
            () -> assertTrue(of(early, FMUCFederation.JoinTimedOut.class).isEmpty(), "a join must not time out before the join timeout has passed"),
            () -> assertEquals(1, of(late, FMUCFederation.JoinTimedOut.class).size(), "a join must time out, once, when the join timeout has passed without a complete answer"),
            () -> assertEquals(Phase.WAITING, federation.getPhase(), "after a join timed out the federation is Waiting"));
    }

    @Test
    @Tag("fmuc-R13")
    public void testFailedJoinMakesTheFederationWaitingAndRecordsTheCause() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);

        federation.joinFailed("refused: not permitted", now.plusSeconds(1), S);

        assertAll(
            () -> assertEquals(Phase.WAITING, federation.getPhase(), "after a refusal the federation is Waiting"),
            () -> assertEquals("refused: not permitted", federation.getLastCause(), "the cause of the last change of state must be kept for the admin console"));
    }

    @Test
    @Tag("fmuc-R14")
    public void testRetryIsDueAfterTheInitialRetryInterval() {
        // Arrange
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);
        federation.joinFailed("refused", now, S);
        final Instant failedAt = now;

        // Act
        final Instant scheduled = federation.getNextAttempt();
        final List<Timed> early = elapse(federation, S.retryInitial().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);

        // Assert
        assertAll(
            () -> assertEquals(failedAt.plus(S.retryInitial()), scheduled, "the next attempt must be scheduled one initial retry interval after the failure"),
            () -> assertTrue(of(early, FMUCFederation.RetryJoin.class).isEmpty(), "no retry may be due before the retry interval has passed"),
            () -> assertEquals(1, of(late, FMUCFederation.RetryJoin.class).size(), "exactly one retry must be due once the retry interval has passed"));
    }

    @Test
    @Tag("fmuc-R14")
    public void testRetryIntervalDoublesAfterEachFailureUpToTheMaximum() {
        // Arrange
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        final List<Long> intervals = new ArrayList<>();

        // Act
        for (int attempt = 0; attempt < 7; attempt++) {
            federation.joinRequested(now, S);
            now = now.plusSeconds(1);
            federation.joinFailed("refused", now, S);
            intervals.add(Duration.between(now, federation.getNextAttempt()).toSeconds());
            now = federation.getNextAttempt();
        }

        // Assert
        assertEquals(List.of(5L, 10L, 20L, 40L, 60L, 60L, 60L), intervals, "the retry interval must start at the initial interval, double after each failure and stop at the maximum");
    }

    @Test
    @Tag("fmuc-R14")
    public void testCompletedJoinResetsTheRetryInterval() {
        // Arrange
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        for (int attempt = 0; attempt < 3; attempt++) {
            federation.joinRequested(now, S);
            federation.joinFailed("refused", now, S);
            now = federation.getNextAttempt();
        }
        federation.joinRequested(now, S);
        federation.joinCompleted(now);

        // Act
        now = now.plusSeconds(60);
        federation.joinRequested(now, S);
        federation.joinFailed("refused", now, S);

        // Assert
        assertEquals(now.plus(S.retryInitial()), federation.getNextAttempt(), "after a completed join the next failure must be retried after the initial interval again");
    }

    @Test
    @Tag("fmuc-R14")
    public void testRetriesGoOnForAsLongAsTheFederationIsWaiting() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);

        final List<Timed> actions = elapse(federation, Duration.ofMinutes(10), S);

        assertTrue(of(actions, FMUCFederation.RetryJoin.class).size() >= 5, "a join that is never answered must be retried again and again: in ten minutes, with a 30 s timeout and at most a minute between attempts, at least five times");
    }

    @Test
    @Tag("fmuc-R10")
    public void testCompletedJoinMakesTheFederationFederatedAndConfirmed() {
        // Arrange
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);
        now = now.plusSeconds(2);

        // Act
        final Instant before = federation.joinCompleted(now);

        // Assert
        assertAll(
            () -> assertNull(before, "a federation that was never confirmed must report no earlier time of confirmation"),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "a completed join makes the federation Federated"),
            () -> assertEquals(Link.CONFIRMED, federation.getLink(), "a completed join confirms the link"),
            () -> assertEquals(now, federation.getLastConfirmed(), "the time last confirmed must be the time the join completed"),
            () -> assertNull(federation.getNextAttempt(), "a federated federation has no attempt scheduled"),
            () -> assertNull(federation.getLinkDeadline(), "a federated federation has no link deadline"));
    }

    @Test
    @Tag("fmuc-R13")
    public void testCompletedJoinDoesNotTimeOut() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);
        federation.joinCompleted(now.plusSeconds(1));

        final List<Timed> actions = elapse(federation, S.joinTimeout().plusSeconds(10), S);

        assertAll(
            () -> assertTrue(of(actions, FMUCFederation.JoinTimedOut.class).isEmpty(), "a join that completed must not time out afterwards"),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "the federation must stay Federated"));
    }

    @Test
    @Tag("fmuc-R63")
    public void testCompletedJoinReturnsTheTimeLastConfirmedBeforeIt() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        final Instant firstJoin = now;
        now = now.plusSeconds(300);
        federation.failure("probe not answered", now, S);
        now = now.plusSeconds(5);
        federation.joinRequested(now, S);
        now = now.plusSeconds(1);

        // Act
        final Instant before = federation.joinCompleted(now);

        // Assert
        assertAll(
            () -> assertEquals(firstJoin, before, "a completed join must return the time last confirmed as it stood before this join: what the joining node sends back is selected by it"),
            () -> assertEquals(now, federation.getLastConfirmed(), "the time last confirmed must then be the time this join completed"));
    }

    @Test
    @Tag("fmuc-R63")
    public void testCompletedJoinReturnsTheTimeTheLastAnsweredProbeWasSent() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        federation.stanzaToSend(stanza("one"), now, S);
        final List<Timed> probes = of(elapse(federation, S.confirmDelay().plusSeconds(2), S), FMUCFederation.SendProbe.class);
        assertEquals(1, probes.size(), "scenario: a probe must follow the stanza");
        final Instant probeSent = probes.get(0).at();
        now = now.plusSeconds(1);
        federation.probeAnswered(((FMUCFederation.SendProbe) probes.get(0).action()).id(), now, S);
        now = now.plusSeconds(100);
        federation.failure("returned as an error", now, S);
        federation.joinRequested(now.plusSeconds(5), S);

        // Act
        final Instant before = federation.joinCompleted(now.plusSeconds(6));

        // Assert
        assertEquals(probeSent, before, "a completed join must return the time at which the last answered probe was sent");
    }

    // --- Sending ----------------------------------------------------------------------------------------------------

    @Test
    @Tag("fmuc-R12")
    public void testStanzaIsSentWhileFederated() {
        final FMUCFederation federation = federated(Role.JOINING, S);
        final Message stanza = stanza("one");

        final List<Action> actions = federation.stanzaToSend(stanza, now, S);

        final List<Action> sends = actionsOf(actions, FMUCFederation.Send.class);
        assertAll(
            () -> assertEquals(1, sends.size(), "a stanza for a federated peer must be sent, once"),
            () -> assertEquals(stanza.toXML(), ((FMUCFederation.Send) sends.get(0)).stanzaXml(), "the stanza must be sent as it was given"));
    }

    @Test
    @Tag("fmuc-R56")
    public void testNothingIsSentUnlessFederated() {
        // Arrange, Act
        final FMUCFederation fresh = new FMUCFederation(PEER, Role.JOINING);
        final FMUCFederation joining = new FMUCFederation(PEER, Role.JOINING);
        joining.joinRequested(now, S);
        final FMUCFederation waiting = new FMUCFederation(PEER, Role.JOINING);
        waiting.joinRequested(now, S);
        waiting.joinFailed("refused", now, S);
        final FMUCFederation interruptedJoining = federated(Role.JOINING, S);
        interruptedJoining.failure("returned as an error", now, S);
        final FMUCFederation interruptedJoined = federated(Role.JOINED, S);
        interruptedJoined.failure("returned as an error", now, S);

        // Assert
        assertAll(
            () -> assertTrue(fresh.stanzaToSend(stanza("one"), now, S).isEmpty(), "nothing is sent to a peer with which there is no federation"),
            () -> assertTrue(joining.stanzaToSend(stanza("one"), now, S).isEmpty(), "nothing but the join request is sent while a join is in progress"),
            () -> assertTrue(waiting.stanzaToSend(stanza("one"), now, S).isEmpty(), "nothing is sent while waiting to retry"),
            () -> assertTrue(interruptedJoining.stanzaToSend(stanza("one"), now, S).isEmpty(), "after a failure the joining node sends the peer nothing more"),
            () -> assertTrue(interruptedJoined.stanzaToSend(stanza("one"), now, S).isEmpty(), "after a failure the joined node sends the peer nothing more"),
            () -> assertEquals(0, interruptedJoining.getHeldCount(), "without hold and repeat no stanza is kept for sending again"));
    }

    // --- Ending -----------------------------------------------------------------------------------------------------

    @Test
    @Tag("fmuc-R51")
    public void testEndingWithoutRetryLeavesNoFederationAndNoDeadline() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(30);

        // Act
        federation.ended("federation switched off for the room", false, false, now, S);
        final List<Timed> later = elapse(federation, Duration.ofMinutes(10), S);

        // Assert
        assertAll(
            () -> assertEquals(Phase.NOT_FEDERATED, federation.getPhase(), "a federation that is ended without retry is Not federated"),
            () -> assertEquals("federation switched off for the room", federation.getLastCause(), "the cause of the end must be kept"),
            () -> assertNull(federation.getNextAttempt(), "no attempt may be scheduled after an end without retry"),
            () -> assertNull(federation.getLinkDeadline(), "no link deadline may be set when the peer's occupants were removed"),
            () -> assertTrue(later.isEmpty(), "a federation that ended has no deadline left: no timer runs for it"),
            () -> assertTrue(federation.stanzaToSend(stanza("one"), now, S).isEmpty(), "nothing is sent to a peer after the federation ended"));
    }

    @Test
    @Tag("fmuc-R51")
    public void testAdministratorsStopOfAJoiningNodeIsFollowedByARetry() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(30);
        final Instant stoppedAt = now;

        // Act
        federation.ended("stopped by an administrator", true, false, now, S);
        final List<Timed> later = elapse(federation, S.retryInitial().plusSeconds(2), S);

        // Assert
        assertAll(
            () -> assertNull(federation.getLinkDeadline(), "no link deadline may be set when the peer's occupants were removed"),
            () -> assertEquals(1, of(later, FMUCFederation.RetryJoin.class).size(), "a federation that an administrator stops may be re-established by the joining node's retry"),
            () -> assertTrue(secondsSinceStart(of(later, FMUCFederation.RetryJoin.class).get(0).at()) >= secondsSinceStart(stoppedAt) + S.retryInitial().toSeconds() - 1, "the retry must wait for the initial retry interval"));
    }

    @Test
    @Tag("fmuc-R52")
    public void testEndNoticeMakesAJoiningNodeWaitAndRetry() {
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(30);

        federation.ended("end notice received", true, false, now, S);

        assertAll(
            () -> assertEquals(Phase.WAITING, federation.getPhase(), "a joining node that receives an end notice while it has occupants is Waiting"),
            () -> assertEquals(now.plus(S.retryInitial()), federation.getNextAttempt(), "it must join again after the initial retry interval"),
            () -> assertTrue(federation.stanzaToSend(stanza("one"), now, S).isEmpty(), "it must stop sending to the peer"));
    }

    @Test
    @Tag("fmuc-R57")
    public void testKeepingThePeersOccupantsSetsTheLinkDeadline() {
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(30);

        federation.ended("end notice received", true, true, now, S);

        assertEquals(now.plus(S.linkTimeout()), federation.getLinkDeadline(), "when the peer's occupants stay listed, they do so until the link timeout has passed since the end notice");
    }

    @Test
    @Tag("fmuc-R50")
    public void testJoinedNodeForgetsAFederationThatEnded() {
        final FMUCFederation federation = federated(Role.JOINED, S);

        federation.ended("the last occupant of the joining node left", false, false, now.plusSeconds(10), S);

        assertAll(
            () -> assertEquals(Phase.NOT_FEDERATED, federation.getPhase(), "a joined node's federation that ended is Not federated"),
            () -> assertNull(federation.getNextAttempt(), "a joined node never schedules a join"));
    }

    // --- What was received ------------------------------------------------------------------------------------------

    @Test
    @Tag("fmuc-R62")
    public void testLatestTimestampReceivedIsKept() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        final Instant first = Instant.parse("2026-11-28T10:00:10.500Z");
        final Instant second = Instant.parse("2026-11-28T10:00:20.250Z");

        // Act
        federation.received(now.plusSeconds(11), first);
        federation.received(now.plusSeconds(21), second);
        federation.received(now.plusSeconds(22), first);
        federation.received(now.plusSeconds(23), null);

        // Assert
        assertAll(
            () -> assertEquals(second, federation.getLatestStamp(), "the latest timestamp received must be kept: an earlier one that arrives later, or a stanza without one, must not replace it"),
            () -> assertEquals(now.plusSeconds(23), federation.getLastReceived(), "the time anything was last received must be kept"));
    }

    @Test
    @Tag("fmuc-R62")
    public void testFederationThatReceivedNoTimestampHasNone() {
        final FMUCFederation federation = federated(Role.JOINING, S);

        federation.received(now.plusSeconds(5), null);

        assertNull(federation.getLatestStamp(), "a peer that sends no timestamps leaves none to hand back");
    }

    // --- The probe --------------------------------------------------------------------------------------------------

    @Test
    @Tag("fmuc-R54")
    public void testProbeFollowsTheFirstStanzaAfterTheConfirmationDelay() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.stanzaToSend(stanza("one"), now, S);
        final Link afterSending = federation.getLink();

        // Act
        final List<Timed> early = elapse(federation, S.confirmDelay().minusSeconds(2), S);
        federation.stanzaToSend(stanza("two"), now, S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);
        final List<Timed> after = elapse(federation, Duration.ofSeconds(10), S);

        // Assert
        assertAll(
            () -> assertEquals(Link.CONFIRMING, afterSending, "after a stanza is sent the link awaits confirmation"),
            () -> assertTrue(of(early, FMUCFederation.SendProbe.class).isEmpty(), "no probe may be sent before the confirmation delay has passed"),
            () -> assertEquals(1, of(late, FMUCFederation.SendProbe.class).size(), "one probe must be sent once the confirmation delay has passed since the first stanza"),
            () -> assertTrue(of(after, FMUCFederation.SendProbe.class).isEmpty(), "no second probe may be sent while the first awaits its answer"));
    }

    @Test
    @Tag("fmuc-R54")
    public void testAnsweredProbeConfirmsTheLinkAsOfTheTimeItWasSent() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.stanzaToSend(stanza("one"), now, S);
        final List<Timed> probes = of(elapse(federation, S.confirmDelay().plusSeconds(2), S), FMUCFederation.SendProbe.class);
        assertEquals(1, probes.size(), "scenario: a probe must follow the stanza");
        final Instant sentAt = probes.get(0).at();
        now = now.plusSeconds(3);

        // Act
        federation.probeAnswered(((FMUCFederation.SendProbe) probes.get(0).action()).id(), now, S);

        // Assert
        assertAll(
            () -> assertEquals(sentAt, federation.getLastConfirmed(), "the time last confirmed must be the time at which the answered probe was sent, not the time its answer arrived"),
            () -> assertEquals(Link.CONFIRMED, federation.getLink(), "an answered probe confirms the link"),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "an answered probe leaves the federation Federated"));
    }

    @Test
    @Tag("fmuc-R54")
    public void testAnswerWithAnUnknownIdentifierIsIgnored() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        final Instant confirmedAtJoin = federation.getLastConfirmed();
        now = now.plusSeconds(60);
        federation.stanzaToSend(stanza("one"), now, S);
        elapse(federation, S.confirmDelay().plusSeconds(2), S);

        // Act
        final List<Action> actions = federation.probeAnswered("not-a-probe-of-this-federation", now, S);

        // Assert
        assertAll(
            () -> assertTrue(actions.isEmpty(), "an answer whose identifier matches no pending probe must cause nothing"),
            () -> assertEquals(confirmedAtJoin, federation.getLastConfirmed(), "an answer whose identifier matches no pending probe must not confirm the link"),
            () -> assertEquals(Link.CONFIRMING, federation.getLink(), "the link must still await confirmation"));
    }

    @Test
    @Tag("fmuc-R54")
    public void testAnswerThatArrivesAfterTheProbeTimeoutIsIgnored() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        final Instant confirmedAtJoin = federation.getLastConfirmed();
        now = now.plusSeconds(60);
        federation.stanzaToSend(stanza("one"), now, S);
        final List<Timed> probes = of(elapse(federation, S.confirmDelay().plusSeconds(2), S), FMUCFederation.SendProbe.class);
        assertEquals(1, probes.size(), "scenario: a probe must follow the stanza");
        elapse(federation, S.probeTimeout().plusSeconds(3), S);

        // Act
        federation.probeAnswered(((FMUCFederation.SendProbe) probes.get(0).action()).id(), now, S);

        // Assert
        assertAll(
            () -> assertEquals(confirmedAtJoin, federation.getLastConfirmed(), "an answer that arrives after the probe timeout must not confirm the link"),
            () -> assertNotEquals(Phase.FEDERATED, federation.getPhase(), "a late answer must not undo the interruption that the unanswered probe caused"));
    }

    @Test
    @Tag("fmuc-R54")
    public void testNewStanzaAfterAnAnsweredProbeIsFollowedByANewProbe() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        federation.stanzaToSend(stanza("one"), now, S);
        final List<Timed> first = of(elapse(federation, S.confirmDelay().plusSeconds(2), S), FMUCFederation.SendProbe.class);
        assertEquals(1, first.size(), "scenario: a probe must follow the first stanza");
        federation.probeAnswered(((FMUCFederation.SendProbe) first.get(0).action()).id(), now, S);
        final List<Timed> quiet = elapse(federation, Duration.ofSeconds(30), S);

        // Act
        federation.stanzaToSend(stanza("two"), now, S);
        final List<Timed> second = of(elapse(federation, S.confirmDelay().plusSeconds(2), S), FMUCFederation.SendProbe.class);

        // Assert
        assertAll(
            () -> assertTrue(of(quiet, FMUCFederation.SendProbe.class).isEmpty(), "with nothing sent since the last answered probe there is nothing to confirm"),
            () -> assertEquals(1, second.size(), "a stanza sent after the last answered probe must be followed by a new probe"),
            () -> assertNotEquals(((FMUCFederation.SendProbe) first.get(0).action()).id(), ((FMUCFederation.SendProbe) second.get(0).action()).id(), "each probe must have an identifier of its own"));
    }

    @Test
    @Tag("fmuc-R54")
    public void testNoProbeIsSentWhileAJoinIsInProgress() {
        final FMUCFederation federation = new FMUCFederation(PEER, Role.JOINING);
        federation.joinRequested(now, S);
        federation.stanzaToSend(stanza("one"), now, S);

        final List<Timed> actions = elapse(federation, S.joinTimeout().minusSeconds(2), S);

        assertTrue(of(actions, FMUCFederation.SendProbe.class).isEmpty(), "no probe is sent while a join is in progress: the join timeout covers that state");
    }

    @Test
    @Tag("fmuc-R58")
    public void testIdleLinkIsProbedAfterTheProbeInterval() {
        final FMUCFederation federation = federated(Role.JOINED, S);

        final List<Timed> early = elapse(federation, S.probeInterval().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);

        assertAll(
            () -> assertTrue(of(early, FMUCFederation.SendProbe.class).isEmpty(), "a link is not probed before nothing has been received for the probe interval"),
            () -> assertEquals(1, of(late, FMUCFederation.SendProbe.class).size(), "a link on which nothing was received for the probe interval must be probed"));
    }

    @Test
    @Tag("fmuc-R58")
    public void testReceivingAnythingRestartsTheIdleCount() {
        final FMUCFederation federation = federated(Role.JOINED, S);
        elapse(federation, Duration.ofMinutes(3), S);
        federation.received(now, null);

        final List<Timed> early = elapse(federation, S.probeInterval().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);

        assertAll(
            () -> assertTrue(of(early, FMUCFederation.SendProbe.class).isEmpty(), "the probe interval counts from the last stanza received"),
            () -> assertEquals(1, of(late, FMUCFederation.SendProbe.class).size(), "the idle probe must be sent one probe interval after the last stanza received"));
    }

    // --- Failure, interruption and loss -----------------------------------------------------------------------------

    @Test
    @Tag("fmuc-R55")
    public void testProbeThatIsNotAnsweredWithinTheProbeTimeoutIsAFailure() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINED, S);
        federation.stanzaToSend(stanza("one"), now, S);
        final List<Timed> probes = of(elapse(federation, S.confirmDelay().plusSeconds(2), S), FMUCFederation.SendProbe.class);
        assertEquals(1, probes.size(), "scenario: a probe must follow the stanza");
        final Instant sentAt = probes.get(0).at();

        // Act
        final List<Timed> early = elapse(federation, Duration.between(now, sentAt.plus(S.probeTimeout()).minusSeconds(2)), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);

        // Assert
        assertAll(
            () -> assertTrue(of(early, FMUCFederation.Interrupted.class).isEmpty(), "a probe has the whole probe timeout to be answered"),
            () -> assertEquals(1, of(late, FMUCFederation.Interrupted.class).size(), "a probe that is not answered within the probe timeout must interrupt the federation, once"),
            () -> assertEquals(Phase.INTERRUPTED, federation.getPhase(), "the joined side of a failed link is Interrupted"));
    }

    @Test
    @Tag("fmuc-R56")
    public void testFailureMakesAJoiningNodeWaitAndJoinAgain() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);

        // Act
        final List<Action> actions = federation.failure("message returned: remote-server-not-found", now, S);

        // Assert
        assertAll(
            () -> assertEquals(1, actionsOf(actions, FMUCFederation.Interrupted.class).size(), "a failure must interrupt the federation"),
            () -> assertTrue(actionsOf(actions, FMUCFederation.Send.class).isEmpty(), "no end notice or other stanza is sent because of a failure"),
            () -> assertEquals(Phase.WAITING, federation.getPhase(), "after a failure the joining node is Waiting"),
            () -> assertEquals(now.plus(S.retryInitial()), federation.getNextAttempt(), "after a failure the joining node joins again after the initial retry interval"),
            () -> assertEquals("message returned: remote-server-not-found", federation.getLastCause(), "the cause of the interruption must be kept"));
    }

    @Test
    @Tag("fmuc-R56")
    public void testFailureMakesAJoinedNodeInterruptedAndItNeverJoins() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINED, S);
        now = now.plusSeconds(60);

        // Act
        final List<Action> actions = federation.failure("probe not answered", now, S);
        final List<Timed> later = elapse(federation, S.linkTimeout().minusSeconds(5), S);

        // Assert
        assertAll(
            () -> assertEquals(1, actionsOf(actions, FMUCFederation.Interrupted.class).size(), "a failure must interrupt the federation"),
            () -> assertNull(federation.getNextAttempt(), "a joined node waits to be joined: it schedules no attempt"),
            () -> assertTrue(of(later, FMUCFederation.RetryJoin.class).isEmpty(), "a joined node never sends a join request"),
            () -> assertTrue(of(later, FMUCFederation.SendProbe.class).isEmpty(), "nothing more is sent to the peer after a failure, probes included"),
            () -> assertEquals(Phase.INTERRUPTED, federation.getPhase(), "the joined node stays Interrupted until the node joins again or the link timeout passes"));
    }

    @Test
    @Tag("fmuc-R57")
    public void testFailureSetsTheLinkDeadlineAndAJoinClearsIt() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.failure("probe not answered", now, S);
        final Instant deadline = federation.getLinkDeadline();
        final Instant failedAt = now;

        // Act
        elapse(federation, S.retryInitial().plusSeconds(1), S);
        federation.joinCompleted(now);
        final List<Timed> later = elapse(federation, S.linkTimeout().plusSeconds(10), S);

        // Assert
        assertAll(
            () -> assertEquals(failedAt.plus(S.linkTimeout()), deadline, "after a failure the peer's occupants stay listed until the link timeout has passed since the failure"),
            () -> assertNull(federation.getLinkDeadline(), "a join that completes clears the link deadline"),
            () -> assertTrue(of(later, FMUCFederation.Lost.class).isEmpty(), "a federation that was re-established in time is not lost"));
    }

    @Test
    @Tag("fmuc-R59")
    public void testFurtherFailuresDoNotMoveTheLinkDeadline() {
        final FMUCFederation federation = federated(Role.JOINED, S);
        now = now.plusSeconds(60);
        federation.failure("probe not answered", now, S);
        final Instant deadline = federation.getLinkDeadline();

        federation.failure("message returned: remote-server-not-found", now.plusSeconds(20), S);

        assertEquals(deadline, federation.getLinkDeadline(), "the link timeout counts from the failure that interrupted the federation: a further error for the same outage must not move it");
    }

    @Test
    @Tag("fmuc-R59")
    public void testJoinedNodeLosesAndForgetsTheFederationAtTheLinkTimeout() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINED, S);
        now = now.plusSeconds(60);
        federation.failure("probe not answered", now, S);

        // Act
        final List<Timed> early = elapse(federation, S.linkTimeout().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);
        final List<Timed> after = elapse(federation, Duration.ofMinutes(10), S);

        // Assert
        assertAll(
            () -> assertTrue(of(early, FMUCFederation.Lost.class).isEmpty(), "the peer's occupants stay listed until the link timeout has passed"),
            () -> assertEquals(1, of(late, FMUCFederation.Lost.class).size(), "when the link timeout has passed without a join, the link is lost, once"),
            () -> assertEquals(Phase.NOT_FEDERATED, federation.getPhase(), "a joined node forgets a federation that is lost"),
            () -> assertTrue(after.isEmpty(), "a forgotten federation has no deadline left"));
    }

    @Test
    @Tag("fmuc-R59")
    public void testJoiningNodeLosesTheLinkAtTheLinkTimeoutAndGoesOnRetrying() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.failure("probe not answered", now, S);

        // Act
        final List<Timed> early = elapse(federation, S.linkTimeout().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);
        final List<Timed> after = elapse(federation, Duration.ofMinutes(5), S);

        // Assert
        assertAll(
            () -> assertTrue(of(early, FMUCFederation.Lost.class).isEmpty(), "the peer's occupants stay listed until the link timeout has passed"),
            () -> assertFalse(of(early, FMUCFederation.RetryJoin.class).isEmpty(), "the joining node tries to join again while the peer's occupants stay listed"),
            () -> assertEquals(1, of(late, FMUCFederation.Lost.class).size(), "when the link timeout has passed without a join completing, the link is lost, once"),
            () -> assertNull(federation.getLinkDeadline(), "once the link is lost there is no link deadline left"),
            () -> assertTrue(of(after, FMUCFederation.Lost.class).isEmpty(), "the link is lost only once"),
            () -> assertFalse(of(after, FMUCFederation.RetryJoin.class).isEmpty(), "a joining node goes on retrying after the link is lost"));
    }

    @Test
    @Tag("fmuc-R59")
    public void testJoiningNodeLosesTheLinkAtTheLinkTimeoutAfterAnEndNotice() {
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.ended("end notice received", true, true, now, S);

        final List<Timed> early = elapse(federation, S.linkTimeout().minusSeconds(2), S);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), S);

        assertAll(
            () -> assertTrue(of(early, FMUCFederation.Lost.class).isEmpty(), "after an end notice the peer's occupants stay listed until the link timeout has passed"),
            () -> assertEquals(1, of(late, FMUCFederation.Lost.class).size(), "when the link timeout has passed since the end notice without a join completing, the link is lost"));
    }

    // --- Both sides of the grace, to the tick -----------------------------------------------------------------------

    @Test
    @Tag("fmuc-R57")
    public void testLinkTimeoutDefaultsToTenSeconds() {
        assertEquals(Duration.ofSeconds(10), FMUCSettings.defaults().linkTimeout(), "the link timeout is short by default (ten seconds), so that an outage longer than a connection that is re-made at once is shown for what it is");
    }

    @Test
    @Tag("fmuc-R57")
    @Tag("fmuc-R59")
    public void testJoiningNodeKeepsThePeersOccupantsOneTickBeforeTheLinkTimeoutAndLosesTheLinkAtIt() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        final Instant failedAt = now;
        federation.failure("probe not answered", now, S);

        // Act
        final List<Timed> beforeTheTimeout = elapse(federation, S.linkTimeout().minusSeconds(1), S);
        final List<Timed> atTheTimeout = elapse(federation, Duration.ofSeconds(1), S);

        // Assert
        assertAll(
            () -> assertTrue(of(beforeTheTimeout, FMUCFederation.Lost.class).isEmpty(), "one tick before the link timeout has passed since the failure, the peer's occupants are still listed"),
            () -> assertEquals(1, of(atTheTimeout, FMUCFederation.Lost.class).size(), "at the tick at which the link timeout has passed since the failure, the link is lost and the peer's occupants are removed"),
            () -> assertEquals(failedAt.plus(S.linkTimeout()), of(atTheTimeout, FMUCFederation.Lost.class).get(0).at(), "the link timeout is counted from the failure"));
    }

    @Test
    @Tag("fmuc-R57")
    @Tag("fmuc-R59")
    public void testJoinedNodeKeepsThePeersOccupantsOneTickBeforeTheLinkTimeoutAndLosesTheLinkAtIt() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINED, S);
        now = now.plusSeconds(60);
        final Instant failedAt = now;
        federation.failure("probe not answered", now, S);

        // Act
        final List<Timed> beforeTheTimeout = elapse(federation, S.linkTimeout().minusSeconds(1), S);
        final Phase phaseBeforeTheTimeout = federation.getPhase();
        final List<Timed> atTheTimeout = elapse(federation, Duration.ofSeconds(1), S);

        // Assert
        assertAll(
            () -> assertTrue(of(beforeTheTimeout, FMUCFederation.Lost.class).isEmpty(), "one tick before the link timeout has passed since the failure, the peer's occupants are still listed"),
            () -> assertEquals(Phase.INTERRUPTED, phaseBeforeTheTimeout, "until then the joined node waits, Interrupted, to be joined again"),
            () -> assertEquals(1, of(atTheTimeout, FMUCFederation.Lost.class).size(), "at the tick at which the link timeout has passed since the failure, the link is lost and the peer's occupants are removed"),
            () -> assertEquals(failedAt.plus(S.linkTimeout()), of(atTheTimeout, FMUCFederation.Lost.class).get(0).at(), "the link timeout is counted from the failure"),
            () -> assertEquals(Phase.NOT_FEDERATED, federation.getPhase(), "a joined node then forgets the federation"));
    }

    @Test
    @Tag("fmuc-R57")
    @Tag("fmuc-R59")
    public void testJoiningNodeKeepsThePeersOccupantsOneTickBeforeTheLinkTimeoutAfterAnEndNoticeAndLosesTheLinkAtIt() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        final Instant endedAt = now;
        federation.ended("end notice received", true, true, now, S);

        // Act
        final List<Timed> beforeTheTimeout = elapse(federation, S.linkTimeout().minusSeconds(1), S);
        final List<Timed> atTheTimeout = elapse(federation, Duration.ofSeconds(1), S);

        // Assert
        assertAll(
            () -> assertTrue(of(beforeTheTimeout, FMUCFederation.Lost.class).isEmpty(), "one tick before the link timeout has passed since the end notice, the peer's occupants are still listed"),
            () -> assertEquals(1, of(atTheTimeout, FMUCFederation.Lost.class).size(), "at the tick at which the link timeout has passed since the end notice, the link is lost"),
            () -> assertEquals(endedAt.plus(S.linkTimeout()), of(atTheTimeout, FMUCFederation.Lost.class).get(0).at(), "the link timeout is counted from the end notice"));
    }

    @Test
    @Tag("fmuc-R57")
    public void testJoinThatCompletesOneTickBeforeTheLinkTimeoutKeepsTheLink() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.failure("probe not answered", now, S);
        final List<Timed> beforeTheJoin = elapse(federation, S.linkTimeout().minusSeconds(1), S);
        assertFalse(of(beforeTheJoin, FMUCFederation.RetryJoin.class).isEmpty(), "scenario: the joining node must have joined again within the link timeout");

        // Act
        federation.joinCompleted(now);
        final List<Timed> later = elapse(federation, S.linkTimeout().plusSeconds(2), S);

        // Assert
        assertAll(
            () -> assertNull(federation.getLinkDeadline(), "a join that completes within the link timeout clears the link deadline"),
            () -> assertTrue(of(later, FMUCFederation.Lost.class).isEmpty(), "a federation re-established one tick before the link timeout is not lost: the peer's occupants are never removed"),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "the federation is Federated again"));
    }

    @Test
    @Tag("fmuc-R59")
    @Tag("fmuc-R14")
    public void testJoinThatCompletesAfterTheLossMakesTheFederationFederatedAgain() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        now = now.plusSeconds(60);
        federation.failure("probe not answered", now, S);
        final List<Timed> untilTheLoss = elapse(federation, S.linkTimeout(), S);
        assertEquals(1, of(untilTheLoss, FMUCFederation.Lost.class).size(), "scenario: the link must be lost at the link timeout");
        assertEquals(Phase.JOINING, federation.getPhase(), "scenario: the join that the retry started must still be in progress when the link is lost");

        // Act
        federation.joinCompleted(now);
        final List<Timed> later = elapse(federation, S.linkTimeout().plusSeconds(2), S);

        // Assert
        assertAll(
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "a join that completes after the loss establishes the federation again"),
            () -> assertNull(federation.getLinkDeadline(), "there is no link deadline left"),
            () -> assertTrue(of(later, FMUCFederation.Lost.class).isEmpty(), "nothing more is lost: the occupants that the join admits again stay"));
    }

    @Test
    @Tag("fmuc-R54")
    public void testFederationSurvivesSerialisation() throws Exception {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, S);
        federation.received(now, Instant.parse("2026-11-28T09:59:59.500Z"));
        federation.stanzaToSend(stanza("one"), now, S);
        elapse(federation, S.confirmDelay().plusSeconds(2), S);

        // Act
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(federation);
        }
        final FMUCFederation copy;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (FMUCFederation) in.readObject();
        }

        // Assert
        assertAll(
            () -> assertEquals(federation.getPeer(), copy.getPeer(), "the peer must survive serialisation: federation state holds only serialisable data"),
            () -> assertEquals(federation.getRole(), copy.getRole(), "the role must survive serialisation"),
            () -> assertEquals(federation.getPhase(), copy.getPhase(), "the phase must survive serialisation"),
            () -> assertEquals(federation.getLink(), copy.getLink(), "the state of the link must survive serialisation"),
            () -> assertEquals(federation.getLatestStamp(), copy.getLatestStamp(), "the latest timestamp must survive serialisation"),
            () -> assertEquals(federation.getLastConfirmed(), copy.getLastConfirmed(), "the time last confirmed must survive serialisation"));
    }

    // --- Hold and repeat (R73 to R75) -------------------------------------------------------------------------------

    private String sendProbeAndReturnId(FMUCFederation federation, FMUCSettings settings) {
        final List<Timed> probes = of(elapse(federation, settings.confirmDelay().plusSeconds(2), settings), FMUCFederation.SendProbe.class);
        assertEquals(1, probes.size(), "scenario: a probe must follow the stanzas that were sent");
        return ((FMUCFederation.SendProbe) probes.get(0).action()).id();
    }

    @Test
    @Tag("fmuc-R73")
    @Tag("fmuc-hold-and-repeat")
    public void testSentStanzasAreHeldUntilAProbeSentAfterThemIsAnswered() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, HOLD);

        // Act
        final List<Action> first = federation.stanzaToSend(stanza("one"), now, HOLD);
        final List<Action> second = federation.stanzaToSend(stanza("two"), now.plusSeconds(1), HOLD);
        final int heldAfterSending = federation.getHeldCount();
        final String probe = sendProbeAndReturnId(federation, HOLD);
        final int heldWhileProbing = federation.getHeldCount();
        federation.probeAnswered(probe, now.plusSeconds(1), HOLD);

        // Assert
        assertAll(
            () -> assertEquals(1, actionsOf(first, FMUCFederation.Send.class).size(), "with hold and repeat a stanza for a federated peer is still sent at once"),
            () -> assertEquals(1, actionsOf(second, FMUCFederation.Send.class).size(), "with hold and repeat a stanza for a federated peer is still sent at once"),
            () -> assertEquals(2, heldAfterSending, "a copy of every stanza sent must be kept"),
            () -> assertEquals(2, heldWhileProbing, "the copies must be kept until the probe is answered"),
            () -> assertEquals(0, federation.getHeldCount(), "an answered probe that was sent after the stanzas confirms them"));
    }

    @Test
    @Tag("fmuc-R73")
    @Tag("fmuc-hold-and-repeat")
    public void testProbeDoesNotConfirmAStanzaSentAfterIt() {
        final FMUCFederation federation = federated(Role.JOINING, HOLD);
        federation.stanzaToSend(stanza("one"), now, HOLD);
        final String probe = sendProbeAndReturnId(federation, HOLD);
        now = now.plusSeconds(1);
        federation.stanzaToSend(stanza("two"), now, HOLD);

        federation.probeAnswered(probe, now.plusSeconds(1), HOLD);

        assertEquals(1, federation.getHeldCount(), "a probe confirms only what was sent before it: the stanza sent after it must still be held");
    }

    @Test
    @Tag("fmuc-R74")
    @Tag("fmuc-hold-and-repeat")
    public void testFailureMakesTheLinkUnconfirmedWithoutInterruptingTheFederation() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, HOLD);
        federation.stanzaToSend(stanza("one"), now, HOLD);
        now = now.plusSeconds(2);

        // Act
        final List<Action> actions = federation.failure("message returned: remote-server-timeout", now, HOLD);

        // Assert
        assertAll(
            () -> assertTrue(actionsOf(actions, FMUCFederation.Interrupted.class).isEmpty(), "with hold and repeat a failure does not interrupt the federation at once"),
            () -> assertTrue(actionsOf(actions, FMUCFederation.Lost.class).isEmpty(), "with hold and repeat a failure does not lose the link at once"),
            () -> assertEquals(Link.UNCONFIRMED, federation.getLink(), "a failure makes the link Unconfirmed"),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "the federation stays Federated while the link is Unconfirmed"),
            () -> assertEquals(1, federation.getHeldCount(), "what was sent and not confirmed stays held"));
    }

    @Test
    @Tag("fmuc-R74")
    @Tag("fmuc-hold-and-repeat")
    public void testNewStanzasAreHeldAndNotSentWhileTheLinkIsUnconfirmed() {
        final FMUCFederation federation = federated(Role.JOINED, HOLD);
        federation.stanzaToSend(stanza("one"), now, HOLD);
        federation.failure("probe not answered", now.plusSeconds(2), HOLD);

        final List<Action> actions = federation.stanzaToSend(stanza("two"), now.plusSeconds(3), HOLD);

        assertAll(
            () -> assertTrue(actionsOf(actions, FMUCFederation.Send.class).isEmpty(), "while the link is Unconfirmed nothing but probes is sent"),
            () -> assertEquals(2, federation.getHeldCount(), "a new stanza is held with the unconfirmed ones"));
    }

    @Test
    @Tag("fmuc-R74")
    @Tag("fmuc-hold-and-repeat")
    public void testUnconfirmedLinkIsProbedAtDoublingIntervals() {
        // Arrange: the default link timeout leaves room for only the first probe, so the doubling is shown with a longer
        // one.
        final FMUCSettings settings = HOLD_LONG_LINK_TIMEOUT;
        final FMUCFederation federation = federated(Role.JOINED, settings);
        federation.stanzaToSend(stanza("one"), now, settings);
        now = now.plusSeconds(2);
        federation.failure("message returned: remote-server-timeout", now, settings);
        final Instant failedAt = now;

        // Act
        final List<Timed> probes = of(elapse(federation, settings.linkTimeout().minusSeconds(5), settings), FMUCFederation.SendProbe.class);

        // Assert
        final List<Long> gaps = new ArrayList<>();
        Instant previous = failedAt;
        for (final Timed probe : probes) {
            gaps.add(Duration.between(previous, probe.at()).toSeconds());
            previous = probe.at();
        }
        assertAll(
            () -> assertEquals(4, probes.size(), "within a link timeout of two minutes, probes at intervals of 5, 10, 20 and 40 seconds fit, and no more: " + gaps),            () -> assertTrue(Math.abs(gaps.get(0) - 5) <= 1, "the first probe follows the failure after the initial retry interval: " + gaps),
            () -> assertTrue(Math.abs(gaps.get(1) - 10) <= 1, "the interval between probes doubles: " + gaps),
            () -> assertTrue(Math.abs(gaps.get(2) - 20) <= 1, "the interval between probes doubles: " + gaps),
            () -> assertTrue(Math.abs(gaps.get(3) - 40) <= 1, "the interval between probes doubles: " + gaps),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "the federation stays Federated until the link timeout"));
    }

    @Test
    @Tag("fmuc-R75")
    @Tag("fmuc-hold-and-repeat")
    public void testAnsweredProbeRepeatsEveryHeldStanzaInOrder() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, HOLD);
        final Message one = stanza("one");
        final Message two = stanza("two");
        final Message three = stanza("three");
        federation.stanzaToSend(one, now, HOLD);
        federation.stanzaToSend(two, now.plusSeconds(1), HOLD);
        now = now.plusSeconds(2);
        federation.failure("message returned: remote-server-timeout", now, HOLD);
        federation.stanzaToSend(three, now.plusSeconds(1), HOLD);
        final List<Timed> probes = of(elapse(federation, HOLD.retryInitial().plusSeconds(2), HOLD), FMUCFederation.SendProbe.class);
        assertFalse(probes.isEmpty(), "scenario: the unconfirmed link must be probed");

        // Act
        final List<Action> actions = federation.probeAnswered(((FMUCFederation.SendProbe) probes.get(probes.size() - 1).action()).id(), now.plusSeconds(1), HOLD);

        // Assert
        final List<String> repeated = actionsOf(actions, FMUCFederation.Send.class).stream().map(action -> ((FMUCFederation.Send) action).stanzaXml()).collect(Collectors.toList());
        assertAll(
            () -> assertEquals(List.of(one.toXML(), two.toXML(), three.toXML()), repeated, "when a probe is answered while the link is Unconfirmed, every held stanza is sent again, in the order first sent"),
            () -> assertTrue(actionsOf(actions, FMUCFederation.Interrupted.class).isEmpty(), "no join takes place: the federation is not interrupted"),
            () -> assertNotEquals(Link.UNCONFIRMED, federation.getLink(), "once a probe is answered the link is no longer Unconfirmed"),
            () -> assertEquals(Phase.FEDERATED, federation.getPhase(), "the federation stays Federated"));
    }

    @Test
    @Tag("fmuc-R75")
    @Tag("fmuc-hold-and-repeat")
    public void testRepeatedStanzasAreConfirmedByTheNextAnsweredProbe() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, HOLD);
        federation.stanzaToSend(stanza("one"), now, HOLD);
        now = now.plusSeconds(2);
        federation.failure("message returned: remote-server-timeout", now, HOLD);
        final List<Timed> probes = of(elapse(federation, HOLD.retryInitial().plusSeconds(2), HOLD), FMUCFederation.SendProbe.class);
        assertFalse(probes.isEmpty(), "scenario: the unconfirmed link must be probed");
        federation.probeAnswered(((FMUCFederation.SendProbe) probes.get(probes.size() - 1).action()).id(), now, HOLD);
        final int heldAfterRepeat = federation.getHeldCount();

        // Act
        final String confirming = sendProbeAndReturnId(federation, HOLD);
        federation.probeAnswered(confirming, now.plusSeconds(1), HOLD);

        // Assert
        assertAll(
            () -> assertEquals(1, heldAfterRepeat, "a repeated stanza stays held until a probe sent after the repeat is answered"),
            () -> assertEquals(0, federation.getHeldCount(), "the probe that follows the repeat confirms the repeated stanzas"),
            () -> assertEquals(Link.CONFIRMED, federation.getLink(), "the link is Confirmed again"));
    }

    @Test
    @Tag("fmuc-R75")
    @Tag("fmuc-hold-and-repeat")
    public void testProbeAnsweredAfterAFailureRepeatsWhatWasSentBeforeTheFailure() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, HOLD);
        final Message one = stanza("one");
        federation.stanzaToSend(one, now, HOLD);
        final String probe = sendProbeAndReturnId(federation, HOLD);
        now = now.plusSeconds(1);
        federation.failure("message returned: remote-server-timeout", now, HOLD);

        // Act
        final List<Action> actions = federation.probeAnswered(probe, now.plusSeconds(1), HOLD);

        // Assert
        final List<String> repeated = actionsOf(actions, FMUCFederation.Send.class).stream().map(action -> ((FMUCFederation.Send) action).stanzaXml()).collect(Collectors.toList());
        assertAll(
            () -> assertEquals(List.of(one.toXML()), repeated, "a probe answer confirms a stanza only if no failure was seen in between: after a failure the stanza is sent again"),
            () -> assertEquals(1, federation.getHeldCount(), "the stanza stays held until the repeat is confirmed"));
    }

    @Test
    @Tag("fmuc-R74")
    @Tag("fmuc-hold-and-repeat")
    public void testLinkStillUnconfirmedAtTheLinkTimeoutIsLostAndRejoined() {
        // Arrange
        final FMUCFederation federation = federated(Role.JOINING, HOLD);
        federation.stanzaToSend(stanza("one"), now, HOLD);
        now = now.plusSeconds(2);
        federation.failure("message returned: remote-server-timeout", now, HOLD);

        // Act
        final List<Timed> early = elapse(federation, HOLD.linkTimeout().minusSeconds(2), HOLD);
        final List<Timed> late = elapse(federation, Duration.ofSeconds(4), HOLD);
        final List<Timed> after = elapse(federation, HOLD.retryMax().plus(HOLD.joinTimeout()), HOLD);

        // Assert
        assertAll(
            () -> assertTrue(of(early, FMUCFederation.Lost.class).isEmpty(), "an Unconfirmed link is given the whole link timeout"),
            () -> assertEquals(1, of(late, FMUCFederation.Lost.class).size(), "a link that is still Unconfirmed when the link timeout has passed is lost: the peer's occupants are removed"),
            () -> assertEquals(0, federation.getHeldCount(), "the held stanzas are discarded"),
            () -> assertNotEquals(Phase.FEDERATED, federation.getPhase(), "the federation is no longer Federated"),
            () -> assertFalse(of(after, FMUCFederation.RetryJoin.class).isEmpty(), "the joining node then re-establishes the federation by a join"));
    }

    @Test
    @Tag("fmuc-R74")
    @Tag("fmuc-hold-and-repeat")
    public void testHoldingMoreThanTheMaximumGivesUpOnTheLink() {
        // Arrange
        final FMUCSettings three = new FMUCSettings(S.joinTimeout(), S.retryInitial(), S.retryMax(), S.confirmDelay(), S.probeInterval(), S.probeTimeout(), S.linkTimeout(), true, 3);
        final FMUCFederation federation = federated(Role.JOINING, three);
        federation.stanzaToSend(stanza("one"), now, three);
        federation.failure("message returned: remote-server-timeout", now.plusSeconds(1), three);
        final List<Action> all = new ArrayList<>();

        // Act
        all.addAll(federation.stanzaToSend(stanza("two"), now.plusSeconds(2), three));
        all.addAll(federation.stanzaToSend(stanza("three"), now.plusSeconds(3), three));
        final int heldAtTheMaximum = federation.getHeldCount();
        all.addAll(federation.stanzaToSend(stanza("four"), now.plusSeconds(4), three));
        now = now.plusSeconds(4);
        all.addAll(elapse(federation, Duration.ofSeconds(2), three).stream().map(Timed::action).collect(Collectors.toList()));

        // Assert
        assertAll(
            () -> assertEquals(3, heldAtTheMaximum, "up to the maximum, stanzas are held"),
            () -> assertEquals(1, actionsOf(all, FMUCFederation.Lost.class).size(), "when more stanzas are held than the maximum, the link is given up as at the link timeout"),
            () -> assertTrue(actionsOf(all, FMUCFederation.Send.class).isEmpty(), "the held stanzas are discarded, not sent"),
            () -> assertEquals(0, federation.getHeldCount(), "the held stanzas are discarded"),
            () -> assertNotEquals(Phase.FEDERATED, federation.getPhase(), "the federation is no longer Federated"));
    }
}
