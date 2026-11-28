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
package org.jivesoftware.openfire.muc;

import org.junit.jupiter.api.Test;
import org.xmpp.packet.JID;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Verifies how a room treats an occupant that is known through another node of a federated room (XEP-0289) when its
 * owner changes a setting that removes occupants: the setting applies to the users who joined the room directly, and
 * the remote occupant, which that node governs (rule R40 of Openfire's FMUC profile), neither stops the change nor is
 * removed by it.
 *
 * @author Matthew Vivian
 */
public class MUCRoomFederatedOccupantTest
{
    @Test
    public void testRoomWithARemoteOccupantCanBeMadeMembersOnly() throws Exception {
        // Arrange
        final MUCRoom room = new MUCRoom();
        final MultiUserChatService service = mock(MultiUserChatService.class);
        lenient().when(service.getServiceDomain()).thenReturn("conference.example.org");
        setField(room, "mucService", service);
        setField(room, "name", "harbour");
        final MUCOccupant remote = mock(MUCOccupant.class);
        lenient().when(remote.isRemoteFmuc()).thenReturn(true);
        lenient().when(remote.getAffiliation()).thenReturn(Affiliation.none);
        lenient().when(remote.getUserAddress()).thenReturn(new JID("cy@west.example/phone"));
        room.occupants.add(remote);

        // Act
        final List<?> presences = room.setMembersOnly(true, Affiliation.owner, null);

        // Assert
        assertAll(
            () -> assertTrue(room.isMembersOnly(), "an owner can make a room with a remote occupant members-only"),
            () -> assertTrue(presences.isEmpty(), "the remote occupant is not kicked by the change"),
            () -> verify(remote, never().description("the remote occupant's role is not changed")).setRole(Role.none));
    }

    private static void setField(final Object target, final String name, final Object value) throws Exception {
        final Field field = MUCRoom.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
