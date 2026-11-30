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

import org.junit.jupiter.api.Test;
import org.xmpp.packet.JID;
import org.xmpp.packet.Message;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that hold and repeat counts an outage from its first failure (R59, R74).
 *
 * @author Matthew Vivian
 */
public class HoldAndRepeatOutageTest
{
    private static final JID PEER = new JID("harbour@talk.south.example");
    private static final Instant T0 = Instant.parse("2026-11-28T10:00:00Z");
    private static final FMUCSettings OFF = FMUCSettings.defaults();
    private static final FMUCSettings ON = new FMUCSettings(OFF.joinTimeout(), OFF.retryInitial(), OFF.retryMax(), OFF.confirmDelay(),
        OFF.probeInterval(), OFF.probeTimeout(), OFF.linkTimeout(), true, OFF.maxUnconfirmed());

    private static Message message(final String body) {
        final Message message = new Message();
        message.setType(Message.Type.groupchat);
        message.setTo(PEER);
        message.setBody(body);
        return message;
    }

    /**
     * Ticks once a second from the first second after start up to and including end, and returns every action.
     */
    private static List<FMUCFederation.Action> tickUntil(final FMUCFederation federation, final Instant start, final Instant end) {
        final List<FMUCFederation.Action> actions = new java.util.ArrayList<>();
        for (Instant now = start.plusSeconds(1); !now.isAfter(end); now = now.plusSeconds(1)) {
            actions.addAll(federation.tick(now, ON));
        }
        return actions;
    }

    @Test
    public void testFailureAfterARepeatThatNoProbeConfirmedKeepsTheDeadlineOfTheOutage() {
        // Arrange: a failure, a probe answered after the initial retry interval, and the held stanza repeated.
        final FMUCFederation federation = new FMUCFederation(PEER, FMUCFederation.Role.JOINING);
        federation.joinRequested(T0, ON);
        federation.joinCompleted(T0);
        federation.stanzaToSend(message("one"), T0, ON);
        final Instant failedAt = T0.plusSeconds(1);
        federation.failure("a message came back with the error 'remote-server-timeout'", failedAt, ON);
        final List<FMUCFederation.Action> probes = tickUntil(federation, failedAt, failedAt.plus(ON.retryInitial()));
        final String probe = ((FMUCFederation.SendProbe) probes.stream().filter(FMUCFederation.SendProbe.class::isInstance).findFirst().orElseThrow()).id();
        final Instant repeatedAt = failedAt.plus(ON.retryInitial()).plusSeconds(1);
        final List<FMUCFederation.Action> repeated = federation.probeAnswered(probe, repeatedAt, ON);

        // Act: the repeat fails as well, before any probe confirmed it.
        final Instant failedAgainAt = repeatedAt.plusSeconds(1);
        federation.failure("a message came back with the error 'remote-server-timeout'", failedAgainAt, ON);
        final Instant firstDeadline = failedAt.plus(ON.linkTimeout());
        final List<FMUCFederation.Action> beforeFirstDeadline = tickUntil(federation, failedAgainAt, firstDeadline.minusSeconds(1));
        final List<FMUCFederation.Action> atFirstDeadline = federation.tick(firstDeadline, ON);

        // Assert
        assertAll(
            () -> assertEquals(1, repeated.size(), "scenario: the held stanza is repeated"),
            () -> assertTrue(beforeFirstDeadline.stream().noneMatch(FMUCFederation.Lost.class::isInstance), "the outage keeps the whole link timeout from its first failure"),
            () -> assertTrue(atFirstDeadline.stream().anyMatch(FMUCFederation.Lost.class::isInstance), "a failure after an unconfirmed repeat does not start a new link timeout: the federation is given up at the deadline of the first failure: " + atFirstDeadline));
    }

    @Test
    public void testProbeAnsweredAfterARepeatEndsTheOutage() {
        // Arrange
        final FMUCFederation federation = new FMUCFederation(PEER, FMUCFederation.Role.JOINING);
        federation.joinRequested(T0, ON);
        federation.joinCompleted(T0);
        federation.stanzaToSend(message("one"), T0, ON);
        final Instant failedAt = T0.plusSeconds(1);
        federation.failure("a message came back with the error 'remote-server-timeout'", failedAt, ON);
        final List<FMUCFederation.Action> probes = tickUntil(federation, failedAt, failedAt.plus(ON.retryInitial()));
        final String probe = ((FMUCFederation.SendProbe) probes.stream().filter(FMUCFederation.SendProbe.class::isInstance).findFirst().orElseThrow()).id();
        final Instant repeatedAt = failedAt.plus(ON.retryInitial()).plusSeconds(1);
        federation.probeAnswered(probe, repeatedAt, ON);
        final List<FMUCFederation.Action> confirming = tickUntil(federation, repeatedAt, repeatedAt.plus(ON.confirmDelay()));
        final String confirmingProbe = ((FMUCFederation.SendProbe) confirming.stream().filter(FMUCFederation.SendProbe.class::isInstance).findFirst().orElseThrow()).id();
        final Instant confirmedAt = repeatedAt.plus(ON.confirmDelay()).plusSeconds(1);
        federation.probeAnswered(confirmingProbe, confirmedAt, ON);

        // Act: a new outage, after the first deadline would have passed.
        final Instant newFailureAt = failedAt.plus(ON.linkTimeout()).minusSeconds(5);
        federation.stanzaToSend(message("two"), newFailureAt.minusSeconds(1), ON);
        federation.failure("a message came back with the error 'remote-server-timeout'", newFailureAt, ON);
        final List<FMUCFederation.Action> after = tickUntil(federation, newFailureAt, newFailureAt.plus(ON.linkTimeout()).minusSeconds(1));

        // Assert
        assertAll(
            () -> assertEquals(1, federation.getHeldCount(),"scenario: only the stanza of the new outage is held"),
            () -> assertTrue(after.stream().noneMatch(FMUCFederation.Lost.class::isInstance), "once a probe confirmed the repeat, a new failure is a new outage with its own link timeout: " + after));
    }

    @Test
    public void testFailureWhileARejoinAwaitsConfirmationKeepsTheDeadlineOfTheOutage() {
        // Arrange: a joined side interrupted by a failure, which the peer then joins again.
        final FMUCFederation federation = new FMUCFederation(PEER, FMUCFederation.Role.JOINED);
        federation.joinCompleted(T0);
        federation.failure("a probe was not answered within the probe timeout", T0, OFF);
        federation.rejoined(T0.plusSeconds(10), ON);
        // The deadline as the rejoin left it: counted from the first failure, but no sooner than the join timeout after
        // the request (R15), which is later than the link timeout of ten seconds.
        final Instant deadline = federation.getLinkDeadline();

        // Act
        federation.stanzaToSend(message("one"), T0.plusSeconds(11), ON);
        final List<FMUCFederation.Action> actions = federation.failure("a presence came back with the error 'remote-server-timeout'", T0.plusSeconds(12), ON);

        // Assert
        assertAll(
            () -> assertTrue(actions.stream().anyMatch(FMUCFederation.Interrupted.class::isInstance), "a failure before the peer showed that the answer reached it interrupts the federation, as without the layer: " + actions),
            () -> assertTrue(federation.getLink() != FMUCFederation.Link.UNCONFIRMED, "the link does not start a new link timeout as Unconfirmed"),
            () -> assertEquals(deadline, federation.getLinkDeadline(), "the occupants are still removed at the deadline counted from the first failure"));
    }
}
