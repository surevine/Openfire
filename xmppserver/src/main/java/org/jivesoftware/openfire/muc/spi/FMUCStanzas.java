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

import org.dom4j.Element;
import org.dom4j.QName;
import org.jivesoftware.openfire.muc.Affiliation;
import org.jivesoftware.openfire.muc.HistoryRequest;
import org.jivesoftware.openfire.muc.Role;
import org.xmpp.packet.IQ;
import org.xmpp.packet.JID;
import org.xmpp.packet.Message;
import org.xmpp.packet.Packet;
import org.xmpp.packet.PacketError;
import org.xmpp.packet.Presence;

import java.time.Instant;
import java.util.Iterator;
import java.util.Optional;

/**
 * The wire format of Federated MUC (XEP-0289) as Openfire sends and reads it: every element and attribute of the
 * 'fmuc' payload, a builder for each stanza that one FMUC node sends to another, and a parser that classifies a
 * stanza received from another node.
 *
 * This class holds no state and performs no I/O, so that the wire format can be tested without a running server.
 *
 * @author Matthew Vivian
 * @see <a href="https://xmpp.org/extensions/xep-0289.html">XEP-0289: Federated MUC for Constrained Environments</a>
 */
final class FMUCStanzas
{
    /**
     * Qualified name of the element that denotes FMUC functionality, as specified by XEP-0289.
     */
    static final QName FMUC = QName.get("fmuc", "http://isode.com/protocol/fmuc");

    private FMUCStanzas() {
    }

    /**
     * What a stanza received from another FMUC node is.
     */
    enum Kind
    {
        /**
         * A presence with which a room asks to federate (it carries the 'muc' element that marks a join).
         */
        JOIN_REQUEST,

        /**
         * A presence with which the joined node refuses a join request.
         */
        REJECT,

        /**
         * A presence between the bare addresses of two rooms that ends their federation ('left' or 'stop').
         */
        END_NOTICE,

        /**
         * An available presence of an occupant of the other node: a join or an update.
         */
        PRESENCE_AVAILABLE,

        /**
         * An unavailable presence of an occupant of the other node: a leave.
         */
        PRESENCE_UNAVAILABLE,

        /**
         * An unavailable presence with status code 303, which announces a new nickname for an occupant.
         */
        NICK_CHANGE,

        /**
         * A groupchat message with a body.
         */
        MESSAGE,

        /**
         * A groupchat message that carries a subject and no body.
         */
        SUBJECT,

        /**
         * A message addressed to one occupant.
         */
        PRIVATE_MESSAGE,

        /**
         * A presence error with the condition 'conflict': the other node refuses an occupant for its nickname.
         */
        COLLISION,

        /**
         * Any other error stanza.
         */
        ERROR,

        /**
         * An IQ stanza.
         */
        IQ,

        /**
         * A stanza that is not one of the forms of the wire format. It is dropped.
         */
        MALFORMED
    }

    /**
     * The result of parsing a stanza received from another FMUC node. Components that do not apply to the kind of
     * stanza are null (or false).
     *
     * @param kind what the stanza is.
     * @param peer the bare address of the room that sent the stanza.
     * @param author the address of the user that the stanza is from or about (the 'from' attribute of the 'fmuc' element).
     * @param nickname the nickname of that user in the sending room (the resource of the stanza's 'from' address).
     * @param role the role announced for the author in a presence.
     * @param affiliation the affiliation announced for the author in a presence.
     * @param stamp the timestamp ('sync_stamp') that the sending node put on the stanza.
     * @param originId the identity of a message ('origin_id'), when it is in the form of a UUID.
     * @param initial true when a join request carries the first-join marker.
     * @param delayed true when the stanza carries a delayed-delivery element.
     * @param delayStamp the original time of a delayed stanza.
     * @param history the amount of history requested in a join request.
     * @param text the human-readable text of a refusal.
     * @param error the condition of an error stanza.
     * @param malformedReason why the stanza is malformed.
     */
    record Parsed(Kind kind, JID peer, JID author, String nickname, Role role, Affiliation affiliation, Instant stamp, String originId, boolean initial, boolean delayed, Instant delayStamp, HistoryRequest history, String text, PacketError.Condition error, String malformedReason) {}

    /**
     * Classifies a stanza received from another FMUC node and extracts what the handler needs from it. This method
     * never throws: a stanza that is not one of the forms of the wire format is returned as {@link Kind#MALFORMED}
     * with the reason.
     *
     * @param stanza the stanza that was received.
     * @param now the current time.
     * @return the parsed representation of the stanza (never null).
     */
    static Parsed parse(Packet stanza, Instant now) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Builds the presence with which a joining node asks to federate: the occupant's own presence, with the 'muc'
     * element, the 'muc#user' item and an 'fmuc' element that carries the first-join marker.
     *
     * @param fromOccupant the address of the occupant in the local room.
     * @param toOccupant the address of the same nickname in the peer room.
     * @param own the occupant's own presence.
     * @param realAddress the real address of the occupant.
     * @param stamp the time at which the local room accepted the presence.
     * @param sinceOrNull the time since which history is requested, or null to request all history that the peer holds.
     * @param includeRealJid true when the real address may be included in the 'muc#user' item.
     * @return the join request.
     */
    static Presence joinRequest(JID fromOccupant, JID toOccupant, Presence own, JID realAddress, Instant stamp, Instant sinceOrNull, boolean includeRealJid) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Builds the presence with which a joined node refuses a join request.
     *
     * @param fromRoom the address of the local room.
     * @param toRoom the address of the room that asked to join.
     * @param reason a human-readable explanation, or null.
     * @return the refusal.
     */
    static Presence reject(JID fromRoom, JID toRoom, String reason) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Builds the presence that ends a federation.
     *
     * @param fromRoom the bare address of the local room.
     * @param toRoom the bare address of the peer room.
     * @param fromJoinedNode true when the local room is the joined node of this federation.
     * @return the end notice.
     */
    static Presence endNotice(JID fromRoom, JID toRoom, boolean fromJoinedNode) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Returns a copy of a stanza that carries an 'fmuc' element naming its author, the time at which the local room
     * accepted it and, on a message, its identity.
     *
     * @param stanza the stanza to copy.
     * @param author the real address of the user that the stanza is from or about.
     * @param stamp the timestamp to send.
     * @param originIdOrNull the identity of a message, or null.
     * @param <S> the type of stanza.
     * @return an enriched copy of the stanza.
     */
    static <S extends Packet> S enrich(S stanza, JID author, Instant stamp, String originIdOrNull) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Returns a copy of a stanza from which every 'fmuc' element is removed.
     *
     * @param stanza the stanza to copy.
     * @param <S> the type of stanza.
     * @return a copy of the stanza, without 'fmuc' child elements.
     */
    @SuppressWarnings("unchecked")
    static <S extends Packet> S strip(S stanza) {
        final S result = (S) stanza.createCopy();
        final Iterator<Element> elementIterator = result.getElement().elementIterator(FMUC);
        while (elementIterator.hasNext()) {
            elementIterator.next();
            elementIterator.remove();
        }
        return result;
    }

    /**
     * Builds the XMPP Ping with which a room asks its peer to confirm that the link between them works.
     *
     * @param fromRoom the bare address of the local room.
     * @param toRoom the bare address of the peer room.
     * @param id the stanza identifier of the probe.
     * @return the probe.
     */
    static IQ probe(JID fromRoom, JID toRoom, String id) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Builds the presence error with which a room returns an announced occupant whose nickname is taken.
     *
     * @param refused the presence that announced the occupant.
     * @param fromOccupant the address of that nickname in the local room.
     * @param toRoom the bare address of the room that announced the occupant.
     * @return the presence error, which keeps the 'fmuc' element of the refused presence.
     */
    static Presence collision(Presence refused, JID fromOccupant, JID toRoom) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Returns the first key by which a message is recognised: the 'origin_id' of its 'fmuc' element.
     *
     * @param message the message.
     * @return the identity of the message when it is in the form of a UUID, otherwise empty.
     */
    static Optional<String> originId(Message message) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }

    /**
     * Returns the second key by which a message is recognised: the nickname of its author, its 'id' attribute and
     * its body together.
     *
     * @param message the message.
     * @return the key, or empty when the message has no 'id' attribute.
     */
    static Optional<String> fallbackKey(Message message) {
        throw new UnsupportedOperationException("Not implemented yet.");
    }
}
