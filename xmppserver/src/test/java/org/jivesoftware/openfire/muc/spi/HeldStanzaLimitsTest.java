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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the limits on what one federation holds for repeating (R74): a number of stanzas, and a total size.
 *
 * @author Matthew Vivian
 */
public class HeldStanzaLimitsTest
{
    private static final JID PEER = new JID("orchard@rooms.north.example");
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final FMUCSettings OFF = FMUCSettings.defaults();
    private static final FMUCSettings ON = new FMUCSettings(OFF.joinTimeout(), OFF.retryInitial(), OFF.retryMax(), OFF.confirmDelay(),
        OFF.probeInterval(), OFF.probeTimeout(), OFF.linkTimeout(), true, OFF.maxUnconfirmed());

    /**
     * A message whose XML is a little over a quarter of the total size that a federation may hold.
     */
    private static Message large(final int n) {
        final Message message = new Message();
        message.setType(Message.Type.groupchat);
        message.setTo(PEER);
        message.setID("large-" + n);
        message.setBody("x".repeat((int) (FMUCFederation.MAX_HELD_CHARACTERS / 4) + 1));
        return message;
    }

    private static FMUCFederation federated() {
        final FMUCFederation federation = new FMUCFederation(PEER, FMUCFederation.Role.JOINING);
        federation.joinRequested(NOW, ON);
        federation.joinCompleted(NOW);
        return federation;
    }

    @Test
    public void testHeldSizeBeyondTheLimitWhileUnconfirmedGivesTheFederationUp() {
        // Arrange
        final FMUCFederation federation = federated();
        federation.stanzaToSend(large(0), NOW, ON);
        federation.failure("a message came back with the error 'remote-server-timeout'", NOW.plusSeconds(1), ON);

        // Act
        for (int n = 1; n <= 4; n++) {
            federation.stanzaToSend(large(n), NOW.plusSeconds(2), ON);
        }
        final List<FMUCFederation.Action> actions = new ArrayList<>(federation.tick(NOW.plusSeconds(3), ON));

        // Assert
        assertEquals(0, federation.getHeldCount(), "copies beyond the size limit are discarded, far below the maximum number");
        assertTrue(actions.stream().anyMatch(FMUCFederation.Lost.class::isInstance), "holding more than the size limit while Unconfirmed gives the federation up, as the count limit does: " + actions);
        assertEquals(FMUCFederation.Phase.WAITING, federation.getPhase(), "the joining side then joins again");
    }

    @Test
    public void testHeldSizeBeyondTheLimitWhileTheLinkWorksDropsTheOldestCopies() {
        // Arrange
        final FMUCFederation federation = federated();

        // Act
        for (int n = 0; n < 5; n++) {
            federation.stanzaToSend(large(n), NOW, ON);
        }
        final List<FMUCFederation.Action> actions = federation.failure("a message came back with the error 'remote-server-timeout'", NOW.plusSeconds(1), ON);

        // Assert
        assertTrue(actions.stream().anyMatch(FMUCFederation.Interrupted.class::isInstance), "a failure after copies were dropped for size interrupts the federation as without the layer: " + actions);
    }

    @Test
    public void testMaximumNumberOfHeldStanzasIsBounded() {
        final FMUCSettings tooMany = new FMUCSettings(OFF.joinTimeout(), OFF.retryInitial(), OFF.retryMax(), OFF.confirmDelay(),
            OFF.probeInterval(), OFF.probeTimeout(), OFF.linkTimeout(), true, 1_000_000);

        assertEquals(FMUCSettings.MAX_UNCONFIRMED_LIMIT, tooMany.withinBounds().maxUnconfirmed(), "the maximum number of held stanzas is kept within its bound");
    }
}
