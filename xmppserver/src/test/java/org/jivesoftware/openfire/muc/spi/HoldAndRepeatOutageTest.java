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

    @Test
    public void testFailureWhileARejoinAwaitsConfirmationKeepsTheDeadlineOfTheOutage() {
        // Arrange: a joined side interrupted by a failure, which the peer then joins again.
        final FMUCFederation federation = new FMUCFederation(PEER, FMUCFederation.Role.JOINED);
        federation.joinCompleted(T0);
        federation.failure("a probe was not answered within the probe timeout", T0, OFF);
        final Instant deadline = federation.getLinkDeadline();
        federation.rejoined(T0.plusSeconds(10), ON);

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
