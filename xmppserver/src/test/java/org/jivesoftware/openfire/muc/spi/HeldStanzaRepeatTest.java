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
import org.xmpp.packet.Packet;
import org.xmpp.packet.Presence;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests how held stanzas are rebuilt and sent again (R75), and what happens when that fails.
 *
 * @author Matthew Vivian
 */
public class HeldStanzaRepeatTest
{
    private static final JID PEER = new JID("orchard@rooms.north.example");
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final FMUCSettings OFF = FMUCSettings.defaults();
    private static final FMUCSettings ON = new FMUCSettings(OFF.joinTimeout(), OFF.retryInitial(), OFF.retryMax(), OFF.confirmDelay(),
        OFF.probeInterval(), OFF.probeTimeout(), OFF.linkTimeout(), true, OFF.maxUnconfirmed());

    @Test
    public void testHeldMessageAndPresenceAreRebuiltAsSent() {
        // Arrange
        final Message message = new Message();
        message.setType(Message.Type.groupchat);
        message.setTo(PEER);
        message.setBody("one");
        final Presence presence = new Presence();
        presence.setTo(PEER);
        presence.setShow(Presence.Show.away);

        // Act
        final Packet rebuiltMessage = FMUCStanzas.fromXml(message.toXML());
        final Packet rebuiltPresence = FMUCStanzas.fromXml(presence.toXML());

        // Assert
        assertInstanceOf(Message.class, rebuiltMessage, "a held message is rebuilt as a message");
        assertEquals("one", ((Message) rebuiltMessage).getBody(), "a rebuilt message keeps its body");
        assertInstanceOf(Presence.class, rebuiltPresence, "a held presence is rebuilt as a presence");
        assertEquals(Presence.Show.away, ((Presence) rebuiltPresence).getShow(), "a rebuilt presence keeps its show");
    }

    @Test
    public void testTextThatIsNotAStanzaIsNotRebuilt() {
        assertNull(FMUCStanzas.fromXml("<message><body>unclosed"), "text that does not parse is not rebuilt");
        assertNull(FMUCStanzas.fromXml("<!DOCTYPE message [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><message><body>&e;</body></message>"), "a document type declaration is refused, as SAXReaderUtil refuses it");
        assertNull(FMUCStanzas.fromXml("<stream/>"), "an element that is not a stanza is not rebuilt");
    }

    @Test
    public void testRepeatThatCannotBeSentInterruptsTheFederationAndDiscardsWhatWasHeld() {
        // Arrange
        final FMUCFederation federation = new FMUCFederation(PEER, FMUCFederation.Role.JOINING);
        federation.joinRequested(NOW, ON);
        federation.joinCompleted(NOW);
        final Message message = new Message();
        message.setType(Message.Type.groupchat);
        message.setTo(PEER);
        message.setBody("one");
        federation.stanzaToSend(message, NOW, ON);
        federation.failure("a message came back with the error 'remote-server-timeout'", NOW.plusSeconds(1), ON);

        // Act
        final List<FMUCFederation.Action> actions = federation.repeatFailed("a held stanza could not be sent again", NOW.plusSeconds(2), ON);

        // Assert
        assertTrue(actions.stream().anyMatch(FMUCFederation.Interrupted.class::isInstance), "a repeat that cannot be sent interrupts the federation, so that a join repairs it: " + actions);
        assertEquals(0, federation.getHeldCount(), "nothing held is left to be confirmed without having been sent");
        assertEquals(FMUCFederation.Phase.WAITING, federation.getPhase(), "the joining side joins again");
    }
}
