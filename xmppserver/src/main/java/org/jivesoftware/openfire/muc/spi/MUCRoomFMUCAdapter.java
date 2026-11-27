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

import org.jivesoftware.openfire.muc.Affiliation;
import org.jivesoftware.openfire.muc.HistoryRequest;
import org.jivesoftware.openfire.muc.MUCOccupant;
import org.jivesoftware.openfire.muc.MUCRoom;
import org.jivesoftware.openfire.muc.Role;
import org.xmpp.packet.JID;
import org.xmpp.packet.Message;
import org.xmpp.packet.Presence;

import javax.annotation.Nonnull;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Gives {@link FMUCHandler} what it needs from a {@link MUCRoom}.
 *
 * @author Matthew Vivian
 */
final class MUCRoomFMUCAdapter implements FMUCRoom
{
    private final MUCRoom room;

    /**
     * Creates an adapter for a room.
     *
     * @param room the room.
     */
    MUCRoomFMUCAdapter(@Nonnull final MUCRoom room) {
        this.room = room;
    }

    @Override
    public JID getJID() {
        return room.getJID();
    }

    @Override
    public boolean isFederationEnabled() {
        return room.isFmucEnabled();
    }

    @Override
    public JID getOutboundPeer() {
        return room.getFmucOutboundNode();
    }

    @Override
    public FMUCMode getOutboundMode() {
        return room.getFmucOutboundMode();
    }

    @Override
    public Set<JID> getPermittedNodes() {
        return room.getFmucInboundNodes();
    }

    @Override
    public boolean isModerated() {
        return room.isModerated();
    }

    @Override
    public boolean canOccupantsChangeSubject() {
        return room.canOccupantsChangeSubject();
    }

    @Override
    public boolean isSemiAnonymous() {
        return !room.canAnyoneDiscoverJID();
    }

    @Override
    public Collection<MUCOccupant> getOccupants() {
        return room.getOccupants();
    }

    @Override
    public MUCOccupant admitRemoteOccupant(JID node, JID author, String nickname, Role role, Affiliation affiliation, Presence presence) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void updateRemoteOccupant(MUCOccupant occupant, Role role, Affiliation affiliation, Presence presence) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void renameRemoteOccupant(MUCOccupant occupant, String newNickname, Presence presence) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void removeRemoteOccupant(MUCOccupant occupant, Integer statusCodeOrNull) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void removeLocalOccupantForConflict(MUCOccupant occupant) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void deliverFederatedMessage(Message message, MUCOccupant author) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void deliverFederatedPrivateMessage(Message message, MUCOccupant sender, MUCOccupant recipient) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public boolean applyFederatedSubject(Message subject, Instant stamp) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public Message getSubjectStanza() {
        return room.getSubjectStanza();
    }

    @Override
    public Instant getSubjectTime() {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public List<Message> getHistory(HistoryRequest requestOrNull) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    @Override
    public void mergeHistory(List<Message> messages) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }
}
