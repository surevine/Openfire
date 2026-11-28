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

import org.jivesoftware.Fixtures;
import org.jivesoftware.openfire.muc.MUCOccupant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.NORTH;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.START;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.WEST;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies what another node may claim about its occupants (R44 as changed by decision 132): it may not announce a
 * user of a domain that this server hosts, so that it can neither speak for that user nor receive the private
 * messages sent to that user's nickname.
 *
 * @author Matthew Vivian
 */
public class FederatedRoomPeerStandingTest
{
    private static final String LOCAL_ALICE = "alice@" + Fixtures.XMPP_DOMAIN + "/x";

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
    public void testLiveAnnouncementOfAUserOfThisServerIsDropped() {
        // Arrange
        h.acceptJoinFrom(WEST, "Cy");
        h.forget();

        // Act
        h.receive(h.peerPresence(WEST, "alice", LOCAL_ALICE, ""));

        // Assert
        assertAll(
            () -> assertTrue(h.room.admitted.isEmpty(), "a node may not announce a user of a domain this server hosts: " + h.room.events),
            () -> assertTrue(h.sent().isEmpty(), "the announcement is dropped without an answer"));
    }

    @Test
    public void testJoinRequestForAUserOfThisServerDoesNotAdmitThatUser() {
        // Arrange
        h.room.permittedNodes.add(WEST);

        // Act
        h.receive(h.joinRequest(WEST, "alice", LOCAL_ALICE));

        // Assert
        assertTrue(h.room.admitted.isEmpty(), "the occupant of a join request that is a user of this server is not admitted: " + h.room.events);
    }

    @Test
    public void testAnswerThatAnnouncesAUserOfThisServerDoesNotAdmitThatUser() {
        // Arrange
        h.room.outboundPeer = NORTH;
        h.localJoins("Ada");

        // Act
        h.receive(h.peerPresence(NORTH, "alice", LOCAL_ALICE, ""));
        h.receive(h.peerPresence(NORTH, "Ben", "ben@north.example/desk", ""));
        h.receive(h.joinSubject(NORTH, "", START.minusSeconds(60)));

        // Assert
        assertEquals(List.of("Ben"), h.room.nicknamesThrough(NORTH), "of the answer, the user of this server is not admitted and the others are");
    }

    @Test
    public void testPrivateMessageToTheNicknameOfAUserOfThisServerDoesNotReachTheNode() {
        // Arrange
        final MUCOccupant ada = h.localJoins("Ada");
        h.acceptJoinFrom(WEST, "Cy");
        h.receive(h.peerPresence(WEST, "alice", LOCAL_ALICE, ""));
        h.forget();

        // Act
        h.handler.propagate(FMUCTestHarness.message("<message type='chat' id='pm-1' from='" + ada.getOccupantJID() + "' to='"
            + FMUCTestHarness.ROOM + "/alice'><body>For Alice only</body></message>"), ada);

        // Assert
        assertTrue(h.sentTo(WEST).isEmpty(), "a private message to that nickname is not sent to the node: " + h.sentTo(WEST));
    }
}
