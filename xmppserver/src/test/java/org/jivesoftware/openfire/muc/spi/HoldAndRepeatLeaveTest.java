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

import org.jivesoftware.openfire.muc.MUCOccupant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.xmpp.packet.IQ;
import org.xmpp.packet.Message;
import org.xmpp.packet.PacketError;

import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.NORTH;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the last contributed occupant leaving ends the federation with an end notice when hold and repeat
 * holds the leave because the link is Unconfirmed (R50, R74).
 *
 * @author Matthew Vivian
 */
public class HoldAndRepeatLeaveTest
{
    private FMUCTestHarness h;

    @BeforeAll
    public static void startServer() throws Exception {
        FMUCTestHarness.startServer();
    }

    @AfterAll
    public static void stopServer() {
        FMUCTestHarness.stopServer();
    }

    @BeforeEach
    public void createHarness() {
        FMUCTestHarness.setFmucEnabledForServer(true);
        h = new FMUCTestHarness();
        h.room.outboundPeer = NORTH;
        final FMUCSettings s = FMUCSettings.defaults();
        h.settings.set(new FMUCSettings(s.joinTimeout(), s.retryInitial(), s.retryMax(), s.confirmDelay(), s.probeInterval(), s.probeTimeout(), s.linkTimeout(), true, s.maxUnconfirmed()));
    }

    private void settle() {
        h.elapse(h.settings.get().confirmDelay().plusSeconds(2));
        for (final IQ probe : h.probesTo(NORTH)) {
            h.answerProbe(probe);
        }
        h.forget();
    }

    @Test
    public void testLastOccupantLeavingWhileUnconfirmedSendsAnEndNotice() {
        // Arrange
        final MUCOccupant ada = h.federateWithNorth();
        settle();
        h.localSays(ada, "m1", "one");
        final Message sent = h.messagesTo(NORTH).stream().filter(message -> message.getBody() != null).findFirst().orElseThrow();
        h.returnUndelivered(sent, PacketError.Condition.remote_server_timeout);
        h.forget();

        // Act
        h.localLeaves(ada);

        // Assert
        assertAll(
            () -> assertEquals(FMUCFederation.Phase.NOT_FEDERATED, h.handler.getOutboundFederation().getPhase(), "the federation is over when the last contributed occupant leaves"),
            () -> assertEquals(1, h.endNoticesTo(NORTH).size(), "the leave was held, so the peer is sent an end notice: " + FMUCTestHarness.describe(h.sentTo(NORTH))));
    }

    @Test
    public void testLastOccupantLeavingOnAWorkingLinkSendsTheLeaveOnly() {
        // Arrange
        final MUCOccupant ada = h.federateWithNorth();
        settle();

        // Act
        h.localLeaves(ada);

        // Assert
        assertAll(
            () -> assertTrue(h.endNoticesTo(NORTH).isEmpty(), "on a working link the leave tells the peer, and no end notice is sent (R50): " + FMUCTestHarness.describe(h.sentTo(NORTH))),
            () -> assertEquals(FMUCFederation.Phase.NOT_FEDERATED, h.handler.getOutboundFederation().getPhase(), "the federation is over when the last contributed occupant leaves"));
    }
}
