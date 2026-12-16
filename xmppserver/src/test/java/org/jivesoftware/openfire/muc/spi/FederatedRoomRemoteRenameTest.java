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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.xmpp.packet.JID;

import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.WEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that {@link FMUCHandler} holds a nickname reserved for a member of the room against an occupant of another
 * node that changes its nickname, as it does when that occupant joins, and that a node that stops disclosing an
 * occupant's real address is applied as an update even when nothing else changes.
 *
 * @author Matthew Vivian
 */
public class FederatedRoomRemoteRenameTest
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
    }

    @Test
    public void testRemoteOccupantCannotTakeANicknameReservedForAnotherMember() {
        // Arrange
        final String cy = h.acceptJoinFrom(WEST, "Cy");
        h.room.reservedNicknames.put("Dora", new JID("dora@east.example"));

        // Act
        h.receive(h.peerPresence(WEST, "Dora", cy, ""));

        // Assert
        assertTrue(h.room.renamed.isEmpty(), "an occupant of another node must not take a nickname reserved for another member: " + h.room.events);
    }

    @Test
    public void testRemoteOccupantCanTakeTheNicknameReservedForItsOwnUser() {
        // Arrange
        final String cy = h.acceptJoinFrom(WEST, "Cy");
        h.room.reservedNicknames.put("Cyrus", new JID(cy).asBareJID());

        // Act
        h.receive(h.peerPresence(WEST, "Cyrus", cy, ""));

        // Assert
        assertEquals(1, h.room.renamed.size(), "the member for whom a nickname is reserved can take it through another node: " + h.room.events);
    }

    @Test
    public void testPresenceThatStopsDisclosingTheAddressIsAnUpdate() {
        // Arrange
        final String cy = h.acceptJoinFrom(WEST, "Cy");
        final String withheld = h.peerPresence(WEST, "Cy", cy, "").replace(" jid='" + cy + "'", "");

        // Act: the same presence arrives twice.
        h.receive(withheld);
        h.receive(withheld);

        // Assert
        assertEquals(1, h.room.updated.size(), "a presence that no longer discloses the real address changes what the room shows, so it is applied, and the same presence again changes nothing: " + h.room.events);
    }
}
