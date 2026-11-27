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
import org.jivesoftware.openfire.muc.Affiliation;
import org.jivesoftware.openfire.muc.MUCOccupant;
import org.jivesoftware.openfire.muc.Role;
import org.jivesoftware.openfire.muc.spi.FMUCFederation.Phase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.xmpp.packet.IQ;
import org.xmpp.packet.JID;
import org.xmpp.packet.Message;
import org.xmpp.packet.Packet;
import org.xmpp.packet.PacketError;
import org.xmpp.packet.Presence;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.DELAY_NS;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.EAST;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.FMUC_NS;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.MUC_NS;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.MUC_USER_NS;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.NORTH;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.ROOM;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.STANZA_ID_NS;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.START;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.STRANGER;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.WEST;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.describe;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.endNotice;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.fmuc;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.fmucAttribute;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.fmucs;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.hasFmucChild;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.isEndNotice;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.isJoinRequest;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.isRefusal;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.item;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.localUser;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.refusal;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.stamp;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.statusCodes;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests of {@link FMUCHandler} against the rules of the FMUC profile
 * (doc/plans/2026-11-28-fmuc-federated-muc-rework.md), written from the rules and from the contracts of the classes
 * around the handler, not from its code.
 *
 * The handler runs on a fake room, with a recording outbox and a clock that the test moves ({@link FMUCTestHarness},
 * which also says how local events and stanzas of other nodes are fed in). The room under test is 'harbour'. 'orchard'
 * (NORTH) is the room that it joins; 'quay' (WEST) and 'mill' (EAST) are rooms that join it.
 *
 * Each test is tagged with the rule that it proves ("fmuc-R10") and with any rule of a later step of the work that it
 * cannot pass without ("fmuc-needs-R57"). Tests of the hold-and-repeat layer also carry "fmuc-hold-and-repeat".
 *
 * @author Matthew Vivian
 */
public class FMUCHandlerTest
{
    private static final String BEN = "ben@north.example/desk";
    private static final String CY = "cy@north.example/phone";
    private static final String DEE = "dee@west.example/tablet";
    private static final String EVE = "eve@east.example/phone";
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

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

    /**
     * The phase of the federation with the room that the room under test joins; Not federated when there is none.
     */
    private Phase outboundPhase() {
        final FMUCFederation federation = h.handler.getOutboundFederation();
        return federation == null ? Phase.NOT_FEDERATED : federation.getPhase();
    }

    /**
     * The phase of the federation with a room that joined the room under test; Not federated when there is none.
     */
    private Phase inboundPhase(JID node) {
        final FMUCFederation federation = h.inbound(node);
        return federation == null ? Phase.NOT_FEDERATED : federation.getPhase();
    }

    private static List<String> nicknames(List<FMUCFakeRoom.Entry> entries) {
        return entries.stream().map(entry -> entry.nickname).collect(Collectors.toList());
    }

    private static List<String> bodies(List<? extends Packet> stanzas) {
        return stanzas.stream().filter(Message.class::isInstance).map(stanza -> ((Message) stanza).getBody()).collect(Collectors.toList());
    }

    private List<String> bodiesGivenToRoom() {
        return h.room.given.stream().map(given -> given.message().getBody()).collect(Collectors.toList());
    }

    /**
     * The messages with a body that were sent to a room.
     */
    private List<Message> chatTo(JID node) {
        return h.messagesTo(node).stream().filter(message -> message.getBody() != null).collect(Collectors.toList());
    }

    /**
     * The messages that carry a subject and no body that were sent to a room.
     */
    private List<Message> subjectsTo(JID node) {
        return h.messagesTo(node).stream().filter(message -> message.getBody() == null && message.getElement().element("subject") != null).collect(Collectors.toList());
    }

    /**
     * The presences sent to a room that are neither end notices nor refusals.
     */
    private List<Presence> occupantPresencesTo(JID node) {
        return h.presencesTo(node).stream().filter(presence -> !isEndNotice(presence) && !isRefusal(presence)).collect(Collectors.toList());
    }

    private static String nicknameOf(Packet stanza) {
        return stanza.getFrom().getResource();
    }

    // ================================================================================================================
    // Establishing a federation: the joining side (R2, R5 to R8, R10 to R14, R76, R79)
    // ================================================================================================================

    @Nested
    public class JoiningSide
    {
        @BeforeEach
        public void configureOutboundPeer() {
            h.room.outboundPeer = NORTH;
        }

        @Test
        @Tag("fmuc-R6")
        public void testEmptyRoomSendsNothing() {
            h.handler.applyConfigurationChanges();
            h.elapse(Duration.ofMinutes(10));

            assertAll(
                () -> assertTrue(h.sent().isEmpty(), "a room without occupants must send nothing, however long it waits: " + describe(h.sent())),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), "a room without occupants is not federated"));
        }

        @Test
        @Tag("fmuc-R6")
        public void testFirstLocalJoinSendsOneJoinRequest() {
            h.localJoins("Ada");

            assertAll(
                () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "the first user to join must cause exactly one join request: " + describe(h.sent())),
                () -> assertEquals(1, h.sentTo(NORTH).size(), "nothing but the join request may be sent while the join is in progress: " + describe(h.sent())),
                () -> assertEquals(Phase.JOINING, outboundPhase(), "once the join request is sent the federation is Joining"));
        }

        @Test
        @Tag("fmuc-R6")
        public void testSwitchingFederationOnWhileUsersArePresentSendsAJoinRequest() {
            h.room.federationEnabled = false;
            h.handler.applyConfigurationChanges();
            h.addLocalOccupant("Ada", "");
            h.forget();

            h.room.federationEnabled = true;
            h.handler.applyConfigurationChanges();

            assertAll(
                () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "switching federation on for an occupied room must start a federation: " + describe(h.sent())),
                () -> assertEquals(Phase.JOINING, outboundPhase(), "once the join request is sent the federation is Joining"));
        }

        @Test
        @Tag("fmuc-R7")
        public void testJoinRequestIsTheFirstOccupantsOwnPresenceInTheWireFormat() {
            h.localJoins("Ada", "<show>away</show><status>Back soon</status>");

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "scenario: one join request must be sent: " + describe(h.sent()));
            final Presence request = h.joinRequestsTo(NORTH).get(0);
            assertAll(
                () -> assertEquals(new JID(ROOM + "/Ada"), request.getFrom(), "a join request must come from the occupant's address in the local room"),
                () -> assertEquals(new JID(NORTH + "/Ada"), request.getTo(), "a join request must go to the same nickname in the peer room"),
                () -> assertEquals(Presence.Show.away, request.getShow(), "a join request is the occupant's own presence, with its 'show'"),
                () -> assertEquals("Back soon", request.getStatus(), "a join request is the occupant's own presence, with its 'status'"),
                () -> assertEquals(1, fmucs(request).size(), "a join request must carry exactly one 'fmuc' element"),
                () -> assertEquals(localUser("Ada").toString(), fmucAttribute(request, "from"), "the 'fmuc' element must name the user's real address"),
                () -> assertEquals("true", fmucAttribute(request, "initial"), "a join request must carry the first-join marker"),
                () -> assertEquals(1, request.getElement().elements(org.dom4j.QName.get("x", MUC_USER_NS)).size(), "a join request must carry exactly one 'muc#user' element"),
                () -> assertEquals("participant", item(request).attributeValue("role"), "the item must state the occupant's role"),
                () -> assertEquals("none", item(request).attributeValue("affiliation"), "the item must state the occupant's affiliation"));
        }

        @Test
        @Tag("fmuc-R7")
        @Tag("fmuc-needs-R26")
        public void testJoinRequestCarriesTheTimeItWasAccepted() {
            h.clock.advance(Duration.ofMillis(120));

            h.localJoins("Ada");

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "scenario: one join request must be sent: " + describe(h.sent()));
            final String stamp = fmucAttribute(h.joinRequestsTo(NORTH).get(0), "sync_stamp");
            assertAll(
                () -> assertNotNull(stamp, "a join request must carry 'sync_stamp'"),
                () -> assertEquals(h.now(), Instant.parse(stamp), "'sync_stamp' must be the time, by this node's clock, at which the room accepted the presence"));
        }

        @Test
        @Tag("fmuc-R7")
        public void testJoinRequestShowsTheRealAddressInTheItemOnlyWhenTheRoomIsNotSemiAnonymous() {
            h.room.semiAnonymous = true;
            h.localJoins("Ada");
            final FMUCTestHarness open = new FMUCTestHarness();
            open.room.outboundPeer = NORTH;
            open.room.semiAnonymous = false;
            open.localJoins("Ada");

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "scenario: the semi-anonymous room must send a join request");
            assertEquals(1, open.joinRequestsTo(NORTH).size(), "scenario: the room that is not anonymous must send a join request");
            assertAll(
                () -> assertNull(item(h.joinRequestsTo(NORTH).get(0)).attributeValue("jid"), "a semi-anonymous room must not put the real address in the 'muc#user' item"),
                () -> assertEquals(localUser("Ada").toString(), fmucAttribute(h.joinRequestsTo(NORTH).get(0), "from"), "'fmuc from' always carries the real address between nodes"),
                () -> assertEquals(localUser("Ada").toString(), item(open.joinRequestsTo(NORTH).get(0)).attributeValue("jid"), "a room that is not semi-anonymous puts the real address in the 'muc#user' item"));
        }

        @Test
        @Tag("fmuc-R7")
        public void testOneJoinRequestIsSentForEachAttempt() {
            h.localJoins("Ada");

            h.localJoins("Bea");
            h.localJoins("Col");
            h.elapse(h.settings.get().joinTimeout().minusSeconds(5));

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "users who join while a join is in progress must not cause further join requests: " + describe(h.sent()));
        }

        @Test
        @Tag("fmuc-R8")
        public void testLocalJoinDoesNotWaitForTheFederation() {
            final MUCOccupant ada = h.addLocalOccupant("Ada", "");

            final Future<?> join = h.handler.join(ada);
            final Future<?> presence = h.handler.propagate(ada.getPresence(), ada);

            assertAll(
                () -> assertTrue(join.isDone(), "a user who joins is admitted at once: the join must not wait for the peer's answer"),
                () -> assertTrue(presence.isDone(), "the user's presence is broadcast at once: it must not wait for the peer"),
                () -> assertEquals(Phase.JOINING, outboundPhase(), "the peer has not answered, so the federation is still Joining"));
        }

        @Test
        @Tag("fmuc-R8")
        public void testLocalMessageDoesNotWaitWhileTheFederationIsDown() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.receive(refusal(NORTH, "No."));

            final Future<?> message = h.handler.propagate(FMUCTestHarness.message("<message type='groupchat' from='" + ROOM + "/Ada' id='m1'><body>Hello</body></message>"), ada);

            assertTrue(message.isDone(), "the room works as an ordinary room whatever the state of the federation: a message must not wait");
        }

        @Test
        @Tag("fmuc-R10")
        public void testJoinCompletesOnTheSubjectFromThePeersBareAddress() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "<status>In a meeting</status>", "moderator", "owner"));
            h.receive(h.peerPresence(NORTH, "Cy", CY, ""));
            final Phase beforeSubject = outboundPhase();
            final int admittedBeforeSubject = h.room.admitted.size();

            h.receive(h.joinSubject(NORTH, "Site link trials", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.JOINING, beforeSubject, "the join is not complete before the subject of the answer has arrived"),
                () -> assertEquals(0, admittedBeforeSubject, "nothing of the answer may be shown to occupants before it is complete"),
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "the subject from the peer's bare address completes the join"),
                () -> assertEquals(List.of("Ben", "Cy"), h.room.nicknamesThrough(NORTH), "the occupants of the answer must be admitted, each known through the peer"));
        }

        @Test
        @Tag("fmuc-R10")
        public void testOccupantOfTheAnswerIsAdmittedAsAnnounced() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "<status>In a meeting</status>", "moderator", "owner"));
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertEquals(List.of("Ben"), nicknames(h.room.admitted), "scenario: Ben must be admitted");
            final FMUCFakeRoom.Entry ben = h.room.admitted.get(0);
            assertAll(
                () -> assertEquals(NORTH, ben.node, "the room must record the node through which the occupant is known"),
                () -> assertEquals(new JID(BEN), ben.user, "the occupant's real address is the one in 'fmuc from'"),
                () -> assertEquals(Role.moderator, ben.role, "the occupant must be admitted with the announced role"),
                () -> assertEquals(Affiliation.owner, ben.affiliation, "the occupant must be admitted with the announced affiliation"),
                () -> assertEquals("In a meeting", ben.presence.getStatus(), "the occupant must be admitted with its current presence"));
        }

        @Test
        @Tag("fmuc-R10")
        public void testJoinCompletesOnASubjectThatCarriesADelay() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.receive("<message type='groupchat' from='" + NORTH + "/Ben' to='" + ROOM + "'><subject>Site link trials</subject>"
                + "<delay xmlns='" + DELAY_NS + "' from='" + NORTH + "' stamp='2026-11-27T16:40:00.000Z'/>"
                + "<fmuc xmlns='" + FMUC_NS + "' from='" + BEN + "' sync_stamp='2026-11-27T16:40:00.000Z'/></message>");

            assertEquals(Phase.FEDERATED, outboundPhase(), "a subject message that carries a delay completes the join, whatever address it comes from");
        }

        @Test
        @Tag("fmuc-R10")
        public void testLiveSubjectChangeFromAPeerThatSendsTimestampsDoesNotCompleteTheJoin() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.receive(h.peerSubject(NORTH, "Ben", BEN, "Changed while you were joining", h.now()));
            final Phase afterLiveChange = outboundPhase();
            h.receive(h.joinSubject(NORTH, "Site link trials", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.JOINING, afterLiveChange, "from a peer that sends timestamps, a subject from an occupant's address without a delay is a live change and does not complete the join"),
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "the subject from the bare address then completes the join"));
        }

        @Test
        @Tag("fmuc-R10")
        public void testFirstSubjectCompletesTheJoinWithAPeerThatSendsNoTimestamps() {
            h.localJoins("Ada");
            h.receive("<presence from='" + NORTH + "/Ben' to='" + ROOM + "'><fmuc xmlns='" + FMUC_NS + "' from='" + BEN + "'/>"
                + FMUCTestHarness.item("participant", "none", BEN) + "</presence>");

            h.receive(h.peerSubject(NORTH, "Ben", BEN, "The subject of a peer that implements the published XEP", null));

            assertAll(
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "from a peer none of whose stanzas carried 'sync_stamp', the first subject message completes the join"),
                () -> assertEquals(List.of("Ben"), h.room.nicknamesThrough(NORTH), "the occupants of the answer must be admitted"));
        }

        @Test
        @Tag("fmuc-R10")
        public void testEchoOfAnOccupantThatTheJoiningNodeContributedIsIgnored() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ada", localUser("Ada").toString(), ""));
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(List.of("Ben"), nicknames(h.room.admitted), "a presence in the answer that names an occupant the joining node itself contributed must be ignored"),
                () -> assertEquals(2, h.room.getOccupants().size(), "the room must hold Ada once, and Ben"),
                () -> assertTrue(h.room.removed.isEmpty() && h.room.removedForConflict.isEmpty(), "the echo must not remove anyone"));
        }

        @Test
        @Tag("fmuc-R10")
        @Tag("fmuc-R13")
        public void testAnswerThatDoesNotCompleteIsDiscarded() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.elapse(h.settings.get().joinTimeout().plusSeconds(2));
            final Phase afterTimeout = outboundPhase();
            h.elapse(h.settings.get().retryInitial().plusSeconds(2));
            h.receive(h.peerPresence(NORTH, "Cy", CY, ""));
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.WAITING, afterTimeout, "without a complete answer within the join timeout the room is Waiting"),
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "scenario: the second attempt must complete"),
                () -> assertEquals(List.of("Cy"), h.room.nicknamesThrough(NORTH), "the partial answer of the first attempt must have been discarded: only the occupants of the complete answer are admitted"));
        }

        @Test
        @Tag("fmuc-R11")
        public void testNothingOfTheAnswerGoesBackToTheJoinedNode() {
            h.localJoins("Ada");
            h.forget();
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "<status>In a meeting</status>"));
            h.receive(h.peerPresence(NORTH, "Cy", CY, ""));
            h.receive(h.joinSubject(NORTH, "Site link trials", START.minusSeconds(3600)));

            final List<Packet> back = h.stanzasTo(NORTH);

            assertTrue(back.stream().noneMatch(stanza -> BEN.equals(fmucAttribute(stanza, "from")) || CY.equals(fmucAttribute(stanza, "from")) || stanza.toXML().contains("Site link trials")),
                "the traffic generated by the join answer must not be sent back to the joined room: " + describe(back));
        }

        @Test
        @Tag("fmuc-R11")
        public void testFmucPayloadIsNotPassedThroughToTheRoom() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "<status>In a meeting</status>"));
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertEquals(List.of("Ben"), nicknames(h.room.admitted), "scenario: Ben must be admitted");
            assertFalse(h.room.admitted.get(0).presence.toXML().contains(FMUC_NS), "the presence that the room shows to local clients must not carry the 'fmuc' payload");
        }

        @Test
        @Tag("fmuc-R12")
        public void testNothingButTheRequestIsSentWhileTheJoinIsInProgress() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.forget();

            h.localJoins("Bea", "<status>Here</status>");
            h.localUpdates(ada, "<show>dnd</show>");
            h.localSays(ada, "m1", "Hello");

            assertTrue(h.sentTo(NORTH).isEmpty(), "while a join is in progress nothing is sent to the peer: " + describe(h.sentTo(NORTH)));
        }

        @Test
        @Tag("fmuc-R12")
        public void testJoiningNodeCatchesThePeerUpWithItsOtherOccupants() {
            h.localJoins("Ada");
            h.localJoins("Bea", "<status>Here</status>");
            h.forget();

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            final List<Presence> sent = occupantPresencesTo(NORTH);
            assertEquals(1, sent.size(), "straight after the join, the current presence of every other contributed occupant must be sent, and none for the request's occupant, who was announced by the request: " + describe(h.sentTo(NORTH)));
            assertAll(
                () -> assertEquals(new JID(ROOM + "/Bea"), sent.get(0).getFrom(), "the presence must come from the occupant's address in the local room"),
                () -> assertEquals(new JID(NORTH + "/Bea"), sent.get(0).getTo(), "a joining node sends an occupant's presence to that nickname in the joined room"),
                () -> assertNull(sent.get(0).getType(), "the presence of an occupant who is present is an available presence"),
                () -> assertEquals("Here", sent.get(0).getStatus(), "the presence must be the occupant's current presence"),
                () -> assertEquals(localUser("Bea").toString(), fmucAttribute(sent.get(0), "from"), "the 'fmuc' element must name the user's real address"));
        }

        @Test
        @Tag("fmuc-R12")
        public void testJoiningNodeFirstAnnouncesThatTheRequestsOccupantHasLeft() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.localJoins("Bea");
            h.localLeaves(ada);
            h.forget();

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            final List<Presence> sent = occupantPresencesTo(NORTH);
            assertEquals(2, sent.size(), "after the join: an unavailable presence for the request's occupant, who left meanwhile, and the presence of the other occupant: " + describe(h.sentTo(NORTH)));
            assertAll(
                () -> assertEquals("Ada", nicknameOf(sent.get(0)), "the leave of the request's occupant must be sent first"),
                () -> assertEquals(Presence.Type.unavailable, sent.get(0).getType(), "the request's occupant has left: its presence must be unavailable"),
                () -> assertEquals("Bea", nicknameOf(sent.get(1)), "the presence of the other contributed occupant follows"),
                () -> assertNull(sent.get(1).getType(), "the other occupant is present"),
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "the federation stands: a contributed occupant is left"));
        }

        @Test
        @Tag("fmuc-R12")
        @Tag("fmuc-needs-R54")
        public void testProbeFollowsTheCatchUp() {
            h.localJoins("Ada");
            h.localJoins("Bea");
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            final boolean probedAtOnce = !h.probesTo(NORTH).isEmpty();
            h.elapse(h.settings.get().confirmDelay().plusSeconds(2));

            assertAll(
                () -> assertFalse(probedAtOnce, "the probe follows after the confirmation delay, so that the peer receives it after the catch-up"),
                () -> assertEquals(1, h.probesTo(NORTH).size(), "a probe must follow the catch-up after the confirmation delay: " + describe(h.sentTo(NORTH))));
        }

        @Test
        @Tag("fmuc-R13")
        public void testRefusalLeavesTheRoomWaitingAndItsUsersUntold() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.forget();

            h.receive(refusal(NORTH, "This room does not permit harbour to join it."));

            assertAll(
                () -> assertEquals(Phase.WAITING, outboundPhase(), "after a refusal the room is Waiting"),
                () -> assertTrue(h.room.events.isEmpty(), "a refusal changes nothing in the room: " + h.room.events),
                () -> assertTrue(h.room.entry(ada).sentDirectly.isEmpty(), "the users of the room are told nothing about a refusal"),
                () -> assertTrue(h.sent().isEmpty(), "nothing is sent in answer to a refusal: " + describe(h.sent())),
                () -> assertEquals(1, h.room.getOccupants().size(), "the room keeps working as an ordinary room: its user stays"));
        }

        @Test
        @Tag("fmuc-R13")
        public void testSilenceLeavesTheRoomWaitingAfterTheJoinTimeout() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.forget();

            h.elapse(h.settings.get().joinTimeout().minusSeconds(2));
            final Phase early = outboundPhase();
            h.elapse(Duration.ofSeconds(4));

            assertAll(
                () -> assertEquals(Phase.JOINING, early, "the join has the whole join timeout to complete"),
                () -> assertEquals(Phase.WAITING, outboundPhase(), "without a complete answer within the join timeout the room is Waiting"),
                () -> assertTrue(h.room.events.isEmpty(), "a join that times out changes nothing in the room: " + h.room.events),
                () -> assertTrue(h.room.entry(ada).sentDirectly.isEmpty(), "the users of the room are told nothing about a join that timed out"));
        }

        @ParameterizedTest
        @EnumSource(value = PacketError.Condition.class, names = {"remote_server_not_found", "remote_server_timeout", "service_unavailable", "recipient_unavailable"})
        @Tag("fmuc-R13")
        @Tag("fmuc-needs-R55")
        public void testJoinRequestReturnedWithADeliveryErrorLeavesTheRoomWaitingAtOnce(PacketError.Condition condition) {
            h.localJoins("Ada");
            assertEquals(1, h.joinRequestsTo(NORTH).size(), "scenario: one join request must be sent");

            h.returnUndelivered(h.joinRequestsTo(NORTH).get(0), condition);

            assertEquals(Phase.WAITING, outboundPhase(), "a join request that is returned with the delivery error " + condition + " has failed: the room is Waiting without waiting for the join timeout");
        }

        @Test
        @Tag("fmuc-R14")
        public void testWaitingRoomTriesAgainAfterTheRetryIntervalWhichDoubles() {
            h.localJoins("Ada");
            h.receive(refusal(NORTH, "No."));
            h.forget();

            h.elapse(h.settings.get().retryInitial().minusSeconds(2));
            final int early = h.joinRequestsTo(NORTH).size();
            h.elapse(Duration.ofSeconds(4));
            final int afterFirstInterval = h.joinRequestsTo(NORTH).size();
            h.receive(refusal(NORTH, "No."));
            h.forget();
            h.elapse(h.settings.get().retryInitial().multipliedBy(2).minusSeconds(2));
            final int earlySecond = h.joinRequestsTo(NORTH).size();
            h.elapse(Duration.ofSeconds(4));

            assertAll(
                () -> assertEquals(0, early, "no new attempt may be made before the initial retry interval has passed"),
                () -> assertEquals(1, afterFirstInterval, "a new join request must be sent once the initial retry interval has passed"),
                () -> assertEquals(0, earlySecond, "after a second failure the interval is doubled"),
                () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "a new join request must be sent once the doubled interval has passed"),
                () -> assertEquals("true", fmucAttribute(h.joinRequestsTo(NORTH).get(0), "initial"), "every join request carries the first-join marker"));
        }

        @Test
        @Tag("fmuc-R14")
        public void testRetriesGoOnForAsLongAsTheRoomHasAContributedOccupant() {
            h.localJoins("Ada");
            h.forget();

            h.elapse(Duration.ofMinutes(10));

            assertTrue(h.joinRequestsTo(NORTH).size() >= 5, "a room whose join is never answered must keep trying for as long as it has an occupant, but sent only " + h.joinRequestsTo(NORTH).size() + " requests in ten minutes");
        }

        @Test
        @Tag("fmuc-R14")
        public void testRetriedRequestIsForAnOccupantWhoIsStillPresent() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.localJoins("Bea");
            h.receive(refusal(NORTH, "No."));
            h.localLeaves(ada);
            h.forget();

            h.elapse(h.settings.get().retryInitial().plusSeconds(2));

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "the room still has a contributed occupant, so it must try again: " + describe(h.sent()));
            assertEquals("Bea", nicknameOf(h.joinRequestsTo(NORTH).get(0)), "the new request must be the presence of an occupant who is in the room");
        }

        @Test
        @Tag("fmuc-R14")
        public void testChangeToTheFederationSettingsCausesAnImmediateAttempt() {
            h.localJoins("Ada");
            h.receive(refusal(NORTH, "No."));
            h.receive(refusal(NORTH, "No."));
            h.forget();

            h.room.permittedNodes.add(WEST);
            h.handler.applyConfigurationChanges();

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "a change to the room's federation settings must cause an attempt at once, without waiting for the retry interval: " + describe(h.sent()));
        }

        @Test
        @Tag("fmuc-R2")
        public void testRoomDoesNotFederateWithItself() {
            h.room.outboundPeer = ROOM;

            h.localJoins("Ada");
            h.elapse(Duration.ofMinutes(2));

            assertAll(
                () -> assertTrue(h.sent().isEmpty(), "a room that is configured to join itself must send nothing: " + describe(h.sent())),
                () -> assertNotEquals(Phase.JOINING, outboundPhase(), "a room must not try to join itself"),
                () -> assertNotEquals(Phase.FEDERATED, outboundPhase(), "a room must not federate with itself"));
        }

        @Test
        @Tag("fmuc-R2")
        public void testRoomRefusesAJoinFromTheNodeThatItIsConfiguredToJoin() {
            h.room.permittedNodes.add(NORTH);

            h.receive(h.joinRequest(NORTH, "Ben", BEN));

            assertAll(
                () -> assertEquals(1, h.presencesTo(NORTH).stream().filter(FMUCTestHarness::isRefusal).count(), "a join from the room's own outbound peer must be refused: " + describe(h.sent())),
                () -> assertTrue(h.room.admitted.isEmpty(), "the occupant of a refused request must not be admitted"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(NORTH), "a refused room is not federated"));
        }

        @Test
        @Tag("fmuc-R5")
        public void testRoomWhoseStoredModeIsPrimaryReplicaDoesNotFederate() {
            h.room.outboundMode = FMUCMode.MasterSlave;

            h.localJoins("Ada");
            h.elapse(Duration.ofMinutes(2));

            assertAll(
                () -> assertTrue(h.sent().isEmpty(), "a room whose stored outbound mode is primary-replica must not federate: " + describe(h.sent())),
                () -> assertNotEquals(Phase.JOINING, outboundPhase(), "no join may be in progress"),
                () -> assertNotEquals(Phase.FEDERATED, outboundPhase(), "the room must not be federated"));
        }

        @Test
        @Tag("fmuc-R5")
        public void testRoomWhoseStoredModeIsPrimaryPrimaryFederates() {
            h.room.outboundMode = FMUCMode.MasterMaster;

            h.localJoins("Ada");

            assertEquals(1, h.joinRequestsTo(NORTH).size(), "a room whose stored outbound mode is primary-primary federates");
        }

        // --- Traffic from the peer while a join is in progress (R76) ---------------------------------------------------

        @Test
        @Tag("fmuc-R76")
        public void testLaterPresenceReplacesWhatThePendingAnswerHoldsForItsAuthor() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "<status>First</status>"));
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "<status>Second</status>"));

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertEquals(List.of("Ben"), nicknames(h.room.admitted), "an author whose presence arrives twice during a join is admitted once");
            assertEquals("Second", h.room.admitted.get(0).presence.getStatus(), "a presence that arrives during a join replaces what the pending answer holds for its author");
        }

        @Test
        @Tag("fmuc-R76")
        public void testUnavailablePresenceRemovesItsAuthorFromThePendingAnswer() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.receive(h.peerPresence(NORTH, "Cy", CY, ""));
            h.receive(h.peerLeave(NORTH, "Ben", BEN));

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(List.of("Cy"), nicknames(h.room.admitted), "an occupant who left the joined room while the join was in progress must not be admitted"),
                () -> assertTrue(h.room.removed.isEmpty(), "an occupant who was never shown must not be shown as leaving"));
        }

        @Test
        @Tag("fmuc-R76")
        public void testLiveMessageIsHeldAndHandledStraightAfterTheAnswerIsApplied() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-1", "Said while you were joining", UUID.randomUUID().toString()));
            final List<String> eventsBeforeCompletion = new ArrayList<>(h.room.events);

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertTrue(eventsBeforeCompletion.isEmpty(), "nothing is shown to occupants before the join completes: " + eventsBeforeCompletion),
                () -> assertEquals(List.of("Said while you were joining"), bodiesGivenToRoom(), "a live message that arrived during the join must be delivered once the answer is applied"),
                () -> assertTrue(h.room.events.indexOf("admit Ben") >= 0 && h.room.events.indexOf("admit Ben") < h.room.events.indexOf("deliver Said while you were joining"),
                    "the answer is applied first and the held message is handled after it: " + h.room.events));
        }

        @Test
        @Tag("fmuc-R76")
        public void testHeldLiveMessagesAreHandledInOrderOfArrival() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-1", "one", UUID.randomUUID().toString()));
            h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-2", "two", UUID.randomUUID().toString()));
            h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-3", "three", UUID.randomUUID().toString()));

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertEquals(List.of("one", "two", "three"), bodiesGivenToRoom(), "live messages held during a join are handled in order of arrival");
        }

        @Test
        @Tag("fmuc-R76")
        @Tag("fmuc-needs-R36")
        public void testDelayedMessageThatArrivesDuringAJoinIsPartOfTheHistoryOfTheAnswer() {
            h.localJoins("Ada");
            h.receive(h.peerHistory(NORTH, "Ben", BEN, "m-0", "Said an hour ago", UUID.randomUUID().toString(), START.minusSeconds(3600)));
            final int givenBeforeCompletion = h.room.given.size();

            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(7200)));

            assertAll(
                () -> assertEquals(0, givenBeforeCompletion, "history is kept aside until the answer is complete"),
                () -> assertEquals(List.of("Said an hour ago"), bodiesGivenToRoom(), "a message with a delay that arrives during a join is part of the answer's history"));
        }

        @Test
        @Tag("fmuc-R76")
        @Tag("fmuc-needs-R34")
        public void testLiveSubjectChangeDuringAJoinIsAppliedAfterTheSubjectOfTheAnswer() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, "", "moderator", "owner"));
            h.receive(h.peerSubject(NORTH, "Ben", BEN, "Changed while you were joining", h.now()));
            final int appliedBeforeCompletion = h.room.appliedSubjects.size();

            h.receive(h.joinSubject(NORTH, "The subject at the join", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(0, appliedBeforeCompletion, "nothing is shown to occupants before the join completes"),
                () -> assertEquals(List.of("The subject at the join", "Changed while you were joining"), h.room.appliedSubjects.stream().map(applied -> applied.subject().getSubject()).collect(Collectors.toList()),
                    "the subject of the answer is applied, and the live change that was held is handled straight after it"));
        }

        // --- Limits (R79) ---------------------------------------------------------------------------------------------

        @Test
        @Tag("fmuc-R79")
        public void testPendingAnswerWithMorePresencesThanTheLimitOnRemoteOccupantsFailsTheJoin() {
            h.localJoins("Ada");

            for (int i = 0; i < 1001; i++) {
                h.receive(h.peerPresence(NORTH, "Guest" + i, "guest" + i + "@north.example/x", ""));
            }
            final Phase afterTooMany = outboundPhase();
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.WAITING, afterTooMany, "a pending answer that grows beyond 1000 presences is discarded and the join has failed"),
                () -> assertTrue(h.room.admitted.isEmpty(), "nothing of a discarded answer may be admitted, also when its subject arrives afterwards"));
        }

        @Test
        @Tag("fmuc-R79")
        public void testPendingAnswerMayHoldAsManyPresencesAsTheLimitOnRemoteOccupants() {
            h.localJoins("Ada");

            for (int i = 0; i < 1000; i++) {
                h.receive(h.peerPresence(NORTH, "Guest" + i, "guest" + i + "@north.example/x", ""));
            }
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "an answer with 1000 occupants is within the limit"),
                () -> assertEquals(1000, h.room.admitted.size(), "all 1000 occupants of the answer must be admitted"));
        }

        @Test
        @Tag("fmuc-R79")
        public void testMoreThanAHundredLiveStanzasHeldDuringAJoinFailTheJoin() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));

            for (int i = 0; i < 101; i++) {
                h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-" + i, "live " + i, UUID.randomUUID().toString()));
            }
            final Phase afterTooMany = outboundPhase();
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.WAITING, afterTooMany, "a pending answer that holds more than 100 live stanzas is discarded and the join has failed"),
                () -> assertTrue(h.room.given.isEmpty(), "none of the held messages of a discarded answer may be delivered"),
                () -> assertTrue(h.room.admitted.isEmpty(), "nothing of a discarded answer may be admitted"));
        }

        @Test
        @Tag("fmuc-R79")
        public void testAHundredLiveStanzasMayBeHeldDuringAJoin() {
            h.localJoins("Ada");
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));

            for (int i = 0; i < 100; i++) {
                h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-" + i, "live " + i, UUID.randomUUID().toString()));
            }
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "100 live stanzas held during a join are within the limit"),
                () -> assertEquals(100, h.room.given.size(), "all 100 held messages must be delivered once the answer is applied"));
        }
    }

    // ================================================================================================================
    // Establishing a federation: the joined side (R3, R4, R9, R15, R16, R79)
    // ================================================================================================================

    @Nested
    public class JoinedSide
    {
        @Test
        @Tag("fmuc-R3")
        public void testJoinFromAPermittedRoomIsAccepted() {
            h.room.permittedNodes.add(WEST);

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(Phase.FEDERATED, inboundPhase(WEST), "a join request from a permitted room makes that room federated"),
                () -> assertEquals(List.of("Dee"), h.room.nicknamesThrough(WEST), "the occupant of the request must be admitted, known through the joining node"),
                () -> assertTrue(h.sentTo(WEST).stream().noneMatch(FMUCTestHarness::isRefusal), "a permitted room must not be refused: " + describe(h.sentTo(WEST))));
        }

        @Test
        @Tag("fmuc-R3")
        public void testJoinFromARoomThatIsNotOnTheListIsRefused() {
            h.room.permittedNodes.add(EAST);
            h.addLocalOccupant("Ada", "<status>Private</status>");
            h.room.store(FMUCTestHarness.message("<message type='groupchat' from='" + ROOM + "/Ada' id='m1'><body>For permitted rooms only</body></message>"));

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(1, h.sentTo(WEST).size(), "a room that is not permitted must be sent the refusal and nothing else: no occupants, no history, no subject: " + describe(h.sentTo(WEST))),
                () -> assertTrue(isRefusal(h.sentTo(WEST).get(0)), "a room that is not permitted must be refused: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.admitted.isEmpty(), "the occupant of a refused request must not be admitted"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), "a refused room is not federated"));
        }

        @Test
        @Tag("fmuc-R3")
        public void testUnsetListPermitsNoRoom() {
            h.room.permittedNodes = null;

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(1, h.sentTo(WEST).stream().filter(FMUCTestHarness::isRefusal).count(), "an unset list permits no room: the request must be refused: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.admitted.isEmpty(), "the occupant of a refused request must not be admitted"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), "a refused room is not federated"));
        }

        @Test
        @Tag("fmuc-R3")
        public void testEmptyListPermitsNoRoom() {
            h.room.permittedNodes.clear();

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(1, h.sentTo(WEST).stream().filter(FMUCTestHarness::isRefusal).count(), "an empty list permits no room: the request must be refused: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.admitted.isEmpty(), "the occupant of a refused request must not be admitted"));
        }

        @Test
        @Tag("fmuc-R3")
        public void testPermissionIsDecidedByTheBareAddressOfTheRoomNotByItsDomain() {
            h.room.permittedNodes.add(new JID("other-room@" + WEST.getDomain()));

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(1, h.sentTo(WEST).stream().filter(FMUCTestHarness::isRefusal).count(), "another room of a permitted room's service is not permitted: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.admitted.isEmpty(), "the occupant of a refused request must not be admitted"));
        }

        @Test
        @Tag("fmuc-R3")
        public void testRefusedRoomCannotPostIntoTheRoom() {
            h.receive(h.joinRequest(WEST, "Dee", DEE));
            h.forget();

            h.receive(h.peerMessage(WEST, "Dee", DEE, "m-1", "Let me in anyway", UUID.randomUUID().toString()));
            h.receive(h.peerPresence(WEST, "Dee", DEE, ""));

            assertTrue(h.room.events.isEmpty(), "a room that was refused must not be able to post into the room or add an occupant to it: " + h.room.events);
        }

        @Test
        @Tag("fmuc-R4")
        public void testRefusalIsOnePresenceBetweenBareAddressesWithAReason() {
            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertEquals(1, h.sent().size(), "a join request that may not be accepted is answered with one presence: " + describe(h.sent()));
            final Packet refusal = h.sent().get(0);
            assertAll(
                () -> assertTrue(refusal instanceof Presence, "a refusal is a presence"),
                () -> assertEquals(ROOM, refusal.getFrom(), "a refusal comes from the room's bare address"),
                () -> assertEquals(WEST, refusal.getTo(), "a refusal goes to the joining room's bare address, not to the full address the request came from"),
                () -> assertNotNull(fmuc(refusal).element("reject"), "a refusal carries 'reject'"),
                () -> assertFalse(fmuc(refusal).elementText("reject").isBlank(), "a refusal carries a reason"));
        }

        @Test
        @Tag("fmuc-R9")
        public void testAnswerIsTheOccupantsThenTheSubjectAllToTheJoiningRoomsBareAddress() {
            h.addLocalOccupant("Ada", "<status>At my desk</status>");
            h.acceptJoinFrom(EAST, "Eve");
            h.room.subject = FMUCTestHarness.message("<message type='groupchat' from='" + ROOM + "/Ada'><subject>Site link trials</subject></message>");
            h.room.subjectTime = START.minusSeconds(600);
            h.room.permittedNodes.add(WEST);

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            final List<Packet> answer = h.stanzasTo(WEST);
            final List<Presence> presences = occupantPresencesTo(WEST);
            assertEquals(3, answer.size(), "with no history, the answer is one presence for each of the two occupants and the subject: " + describe(answer));
            final Packet last = answer.get(answer.size() - 1);
            assertAll(
                () -> assertTrue(answer.stream().allMatch(stanza -> WEST.equals(stanza.getTo())), "every stanza of the answer goes to the joining room's bare address: " + describe(answer)),
                () -> assertEquals(List.of("Ada", "Eve"), presences.stream().map(FMUCHandlerTest::nicknameOf).sorted().collect(Collectors.toList()), "one presence for each occupant that is not known through the joining node"),
                () -> assertTrue(answer.get(0) instanceof Presence && answer.get(1) instanceof Presence, "the occupants come before the subject: " + describe(answer)),
                () -> assertTrue(last instanceof Message && ((Message) last).getSubject() != null, "the subject comes last: " + describe(answer)),
                () -> assertEquals("Site link trials", ((Message) last).getSubject(), "the subject of the answer is the room's current subject"),
                () -> assertEquals(ROOM, last.getFrom(), "the subject of the answer comes from the room's bare address"));
        }

        @Test
        @Tag("fmuc-R9")
        public void testAnswerCarriesEachOccupantsCurrentPresence() {
            h.addLocalOccupant("Ada", "<show>dnd</show><status>At my desk</status>");
            h.room.permittedNodes.add(WEST);

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertEquals(1, occupantPresencesTo(WEST).size(), "the answer must carry one presence for the one occupant: " + describe(h.sentTo(WEST)));
            final Presence ada = occupantPresencesTo(WEST).get(0);
            assertAll(
                () -> assertEquals(new JID(ROOM + "/Ada"), ada.getFrom(), "an occupant's presence comes from its address in the room"),
                () -> assertNull(ada.getType(), "an occupant who is present has an available presence"),
                () -> assertEquals(Presence.Show.dnd, ada.getShow(), "the answer carries the occupant's current presence, with its 'show'"),
                () -> assertEquals("At my desk", ada.getStatus(), "the answer carries the occupant's current presence, with its 'status'"),
                () -> assertEquals(1, fmucs(ada).size(), "each stanza of the answer carries one 'fmuc' element"),
                () -> assertEquals(localUser("Ada").toString(), fmucAttribute(ada, "from"), "the 'fmuc' element names the occupant's real address"),
                () -> assertNull(fmucAttribute(ada, "initial"), "only a join request carries the first-join marker"));
        }

        @Test
        @Tag("fmuc-R9")
        public void testOccupantOfTheRequestIsAdmittedAndNotSentBack() {
            h.addLocalOccupant("Ada", "");
            h.room.permittedNodes.add(WEST);

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(List.of("Dee"), nicknames(h.room.admitted), "the occupant named in the request is admitted"),
                () -> assertEquals(WEST, h.room.admitted.get(0).node, "the occupant named in the request is known through the joining node"),
                () -> assertEquals(new JID(DEE), h.room.admitted.get(0).user, "the occupant's real address is the one in 'fmuc from'"),
                () -> assertTrue(h.sentTo(WEST).stream().noneMatch(stanza -> DEE.equals(fmucAttribute(stanza, "from"))), "the occupant named in the request is not sent back to the joining node: " + describe(h.sentTo(WEST))));
        }

        @Test
        @Tag("fmuc-R9")
        public void testAnswerToANodeDoesNotListTheOccupantsKnownThroughThatNode() {
            h.acceptJoinFrom(WEST, "Cy");
            h.receive(h.peerPresence(WEST, "Dee", DEE, ""));
            h.addLocalOccupant("Ada", "");
            h.forget();

            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));

            assertEquals(List.of("Ada"), occupantPresencesTo(WEST).stream().map(FMUCHandlerTest::nicknameOf).collect(Collectors.toList()),
                "the answer lists the occupants that are not known through the joining node, and none that are: " + describe(h.sentTo(WEST)));
        }

        @Test
        @Tag("fmuc-R9")
        public void testRoomWithoutSubjectAnswersWithAnEmptySubject() {
            h.room.permittedNodes.add(WEST);

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            assertEquals(1, subjectsTo(WEST).size(), "a room without a subject still completes its answer with a subject message: " + describe(h.sentTo(WEST)));
            final Message subject = subjectsTo(WEST).get(0);
            assertAll(
                () -> assertEquals("", subject.getElement().elementText("subject"), "a room that has no subject sends an empty one"),
                () -> assertEquals(ROOM, subject.getFrom(), "the subject of the answer comes from the room's bare address"),
                () -> assertEquals(Message.Type.groupchat, subject.getType(), "the subject is a groupchat message"));
        }

        @Test
        @Tag("fmuc-R9")
        @Tag("fmuc-needs-R35")
        public void testHistoryIsSentBetweenTheOccupantsAndTheSubject() {
            final MUCOccupant ada = h.localJoins("Ada");
            h.localSays(ada, "m1", "first");
            h.clock.advance(Duration.ofSeconds(30));
            h.localSays(ada, "m2", "second");
            h.room.permittedNodes.add(WEST);
            h.forget();

            h.receive(h.joinRequest(WEST, "Dee", DEE));

            final List<Packet> answer = h.stanzasTo(WEST);
            assertEquals(4, answer.size(), "the answer is the occupant, the two history messages and the subject: " + describe(answer));
            assertAll(
                () -> assertTrue(answer.get(0) instanceof Presence, "the occupants come first: " + describe(answer)),
                () -> assertEquals(List.of("first", "second"), bodies(answer.subList(1, 3)), "the history follows the occupants, oldest first"),
                () -> assertNotNull(((Message) answer.get(3)).getSubject(), "the subject comes last: " + describe(answer)));
        }

        // --- The first-join marker (R15) ------------------------------------------------------------------------------

        /**
         * WEST is federated and the room knows Cy and Dee through it.
         */
        private void westIsFederatedWithCyAndDee() {
            h.acceptJoinFrom(WEST, "Cy");
            h.receive(h.peerPresence(WEST, "Dee", DEE, "<status>Old</status>"));
            assertEquals(List.of("Cy", "Dee"), h.room.nicknamesThrough(WEST), "scenario: the room must know Cy and Dee through the joining node");
            h.forget();
        }

        @Test
        @Tag("fmuc-R15")
        public void testMarkerFromAFederatedNodeIsHandledAsANewJoin() {
            h.addLocalOccupant("Ada", "");
            westIsFederatedWithCyAndDee();

            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));

            assertAll(
                () -> assertEquals(1, subjectsTo(WEST).size(), "a join request with the marker from a federated node is answered as a new join: " + describe(h.sentTo(WEST))),
                () -> assertEquals(List.of("Ada"), occupantPresencesTo(WEST).stream().map(FMUCHandlerTest::nicknameOf).collect(Collectors.toList()), "the answer lists the room's occupants again"),
                () -> assertEquals(Phase.FEDERATED, inboundPhase(WEST), "the node is federated"));
        }

        @Test
        @Tag("fmuc-R15")
        public void testResetKeepsAnOccupantThatIsAnnouncedAgainAndShowsNoChange() {
            westIsFederatedWithCyAndDee();

            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));

            assertAll(
                () -> assertTrue(h.room.removed.isEmpty(), "the reset is done by difference: nobody is removed when the request arrives: " + h.room.events),
                () -> assertTrue(h.room.admitted.isEmpty(), "an occupant that is announced again is kept, not admitted a second time: " + h.room.events),
                () -> assertEquals(List.of("Cy", "Dee"), h.room.nicknamesThrough(WEST), "both occupants are still listed"));
        }

        @Test
        @Tag("fmuc-R15")
        public void testOccupantNotAnnouncedAgainIsRemovedWhenTheNodesFirstMessageArrives() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.forget();

            h.receive(h.peerMessage(WEST, "Cy", "cy@west.example/phone", "m-1", "Back again", UUID.randomUUID().toString()));

            assertAll(
                () -> assertEquals(List.of("Dee"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "an occupant that the node did not announce again by its first message is removed and shown as leaving"),
                () -> assertEquals(List.of("Cy"), h.room.nicknamesThrough(WEST), "the occupant that was announced again stays"));
        }

        @Test
        @Tag("fmuc-R15")
        public void testOccupantAnnouncedAgainBeforeTheFirstMessageIsKeptAndUpdated() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.forget();

            h.receive(h.peerPresence(WEST, "Dee", DEE, "<status>New</status>"));
            h.receive(h.peerMessage(WEST, "Cy", "cy@west.example/phone", "m-1", "Back again", UUID.randomUUID().toString()));

            assertAll(
                () -> assertTrue(h.room.removed.isEmpty(), "an occupant that is announced again is not removed: " + h.room.events),
                () -> assertTrue(h.room.admitted.isEmpty(), "an occupant that is announced again is kept, not admitted a second time: " + h.room.events),
                () -> assertEquals(List.of("Dee"), nicknames(h.room.updated), "an occupant that is announced again with a changed presence is updated"),
                () -> assertEquals("New", h.room.entry(h.room.occupant("Dee")).presence.getStatus(), "the occupant has the presence that was announced"));
        }

        @Test
        @Tag("fmuc-R15")
        public void testOccupantNotAnnouncedAgainIsRemovedWhenTheNodesFirstSubjectChangeArrives() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.forget();

            h.receive(h.peerSubject(WEST, "Cy", "cy@west.example/phone", "A new subject", h.now()));

            assertEquals(List.of("Dee"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "an occupant that the node did not announce again by its first subject change is removed");
        }

        @Test
        @Tag("fmuc-R15")
        @Tag("fmuc-needs-R54")
        public void testOccupantNotAnnouncedAgainIsRemovedWhenTheNodesFirstProbeArrives() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.forget();

            h.handler.probeReceived(WEST);

            assertEquals(List.of("Dee"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "an occupant that the node did not announce again by its first probe is removed");
        }

        @Test
        @Tag("fmuc-R15")
        public void testWithoutFurtherTrafficNothingIsRemovedUntilTheLinkTimeoutHasPassedSinceTheRequest() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.forget();

            h.elapse(h.settings.get().linkTimeout().minusSeconds(3));
            final List<String> early = h.room.nicknamesThrough(WEST);
            h.elapse(Duration.ofSeconds(6));

            assertAll(
                () -> assertEquals(List.of("Cy", "Dee"), early, "if no message, subject change or probe arrives, nothing is removed before the link timeout has passed since the request"),
                () -> assertEquals(List.of("Cy"), h.room.nicknamesThrough(WEST), "once the link timeout has passed since the request, the occupant that was not announced again is removed"));
        }

        @Test
        @Tag("fmuc-R15")
        public void testFurtherRequestDoesNotRestartTheCount() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.elapse(h.settings.get().linkTimeout().dividedBy(2));
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));

            h.elapse(h.settings.get().linkTimeout().dividedBy(2).plusSeconds(3));

            assertEquals(List.of("Cy"), h.room.nicknamesThrough(WEST), "the link timeout counts from the first request: a further request must not keep an occupant that is never announced again listed for longer");
        }

        // --- Requests without the marker (R16) ----------------------------------------------------------------------

        @Test
        @Tag("fmuc-R16")
        public void testRequestWithoutMarkerFromARoomThatIsNotFederatedIsANewJoin() {
            h.addLocalOccupant("Ada", "");
            h.room.permittedNodes.add(WEST);

            h.receive(h.joinRequestWithoutMarker(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(Phase.FEDERATED, inboundPhase(WEST), "a join request without the marker from a room that is not federated is handled as a new join"),
                () -> assertEquals(1, subjectsTo(WEST).size(), "it is answered: " + describe(h.sentTo(WEST))),
                () -> assertEquals(List.of("Dee"), h.room.nicknamesThrough(WEST), "its occupant is admitted"));
        }

        @Test
        @Tag("fmuc-R16")
        public void testRequestWithoutMarkerFromARoomThatIsNotPermittedIsRefused() {
            h.receive(h.joinRequestWithoutMarker(WEST, "Dee", DEE));

            assertAll(
                () -> assertEquals(1, h.sentTo(WEST).stream().filter(FMUCTestHarness::isRefusal).count(), "the permitted list applies to a request without the marker too: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.admitted.isEmpty(), "the occupant of a refused request must not be admitted"));
        }

        @Test
        @Tag("fmuc-R16")
        public void testPresenceWithMucElementFromAFederatedNodeForANewAuthorIsOneMoreOccupant() {
            westIsFederatedWithCyAndDee();

            h.receive(h.joinRequestWithoutMarker(WEST, "Fay", "fay@west.example/laptop"));

            assertAll(
                () -> assertEquals(List.of("Fay"), nicknames(h.room.admitted), "it is one more occupant joining, which is what older servers send for every occupant"),
                () -> assertTrue(subjectsTo(WEST).isEmpty(), "one more occupant joining gets no join answer: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.removed.isEmpty(), "nobody is removed: there is no reset"),
                () -> assertEquals(List.of("Cy", "Dee", "Fay"), h.room.nicknamesThrough(WEST), "the node's occupants are those before, and the new one"));
        }

        @Test
        @Tag("fmuc-R16")
        public void testSecondSessionOfAUserUnderTheSameNicknameIsOneMoreOccupant() {
            westIsFederatedWithCyAndDee();

            h.receive(h.joinRequestWithoutMarker(WEST, "Dee", "dee@west.example/phone"));

            assertAll(
                () -> assertTrue(subjectsTo(WEST).isEmpty(), "a second session of a user who is already present under the same nickname is not a node joining again: no answer is sent: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.removed.isEmpty(), "nobody is removed: there is no reset"));
        }

        @Test
        @Tag("fmuc-R16")
        public void testRequestWithoutMarkerForTheFullAddressOfAKnownOccupantIsTheNodeJoiningAgain() {
            h.addLocalOccupant("Ada", "");
            westIsFederatedWithCyAndDee();

            h.receive(h.joinRequestWithoutMarker(WEST, "Dee", DEE));
            final int answers = subjectsTo(WEST).size();
            final List<String> removedAtOnce = h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList());
            h.receive(h.peerMessage(WEST, "Dee", DEE, "m-1", "Back again", UUID.randomUUID().toString()));

            assertAll(
                () -> assertEquals(1, answers, "a node that kept its state does not announce an occupant it already announced: the node has lost its state and is joining again, so it is answered: " + describe(h.sentTo(WEST))),
                () -> assertTrue(removedAtOnce.isEmpty(), "the reset is done by difference"),
                () -> assertEquals(List.of("Cy"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "the occupant that the node does not announce again is removed when its first message arrives"));
        }

        @Test
        @Tag("fmuc-R16")
        public void testRequestWithoutMarkerForANicknameHeldThroughThatNodeByAnotherUserIsTheNodeJoiningAgain() {
            westIsFederatedWithCyAndDee();

            h.receive(h.joinRequestWithoutMarker(WEST, "Dee", "someone-else@west.example/laptop"));

            assertEquals(1, subjectsTo(WEST).size(), "a nickname that the node holds for another user cannot be announced by a node that kept its state: the node is joining again, so it is answered: " + describe(h.sentTo(WEST)));
        }

        @Test
        @Tag("fmuc-R16")
        public void testPresenceWithMucElementForAnOccupantAwaitingConfirmationConfirmsItWithoutASecondReset() {
            westIsFederatedWithCyAndDee();
            h.receive(h.joinRequest(WEST, "Cy", "cy@west.example/phone"));
            h.forget();

            h.receive(h.joinRequestWithoutMarker(WEST, "Dee", DEE));
            final int answers = subjectsTo(WEST).size();
            h.receive(h.peerMessage(WEST, "Cy", "cy@west.example/phone", "m-1", "Back again", UUID.randomUUID().toString()));

            assertAll(
                () -> assertEquals(0, answers, "an occupant that awaits confirmation after a reset is confirmed by its presence: there is no second reset and no second answer: " + describe(h.sentTo(WEST))),
                () -> assertTrue(h.room.removed.isEmpty(), "the confirmed occupant is not removed when the node's first message arrives: " + h.room.events),
                () -> assertEquals(List.of("Cy", "Dee"), h.room.nicknamesThrough(WEST), "both occupants are listed"));
        }

        // --- The limit on occupants through one node (R79) --------------------------------------------------------------

        @Test
        @Tag("fmuc-R79")
        public void testRoomAdmitsAtMostAThousandOccupantsThroughOneNode() {
            h.acceptJoinFrom(WEST, "Cy");

            for (int i = 0; i < 1005; i++) {
                h.receive(h.peerPresence(WEST, "Guest" + i, "guest" + i + "@west.example/x", ""));
            }

            assertEquals(1000, h.room.nicknamesThrough(WEST).size(), "a room admits at most 1000 occupants through one node and drops announcements beyond that");
        }

        @Test
        @Tag("fmuc-R79")
        public void testLimitOnOccupantsThroughOneNodeDoesNotCountOtherNodes() {
            h.acceptJoinFrom(WEST, "Cy");
            h.acceptJoinFrom(EAST, "Eve");
            for (int i = 0; i < 999; i++) {
                h.receive(h.peerPresence(WEST, "Guest" + i, "guest" + i + "@west.example/x", ""));
            }
            h.forget();

            h.receive(h.peerPresence(EAST, "Eli", "eli@east.example/x", ""));
            h.receive(h.peerPresence(WEST, "OneTooMany", "onetoomany@west.example/x", ""));

            assertEquals(List.of("Eli"), nicknames(h.room.admitted), "the limit is for each node: an occupant of another node is admitted when one node is full, and the full node's next occupant is not");
        }
    }

    // ================================================================================================================
    // Ending a federation (R48, R50 to R53)
    // ================================================================================================================

    @Nested
    public class Ending
    {
        private static final JID MEADOW = new JID("meadow@rooms.other.example");

        @Test
        @Tag("fmuc-R50")
        public void testJoiningNodeSendsTheLeaveOfItsLastOccupantAndRegardsTheFederationAsOver() {
            final MUCOccupant ada = h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.localLeaves(ada);
            final List<Packet> sent = h.stanzasTo(NORTH);
            h.elapse(Duration.ofMinutes(10));

            assertEquals(1, sent.size(), "when its last contributed occupant leaves, a joining node sends that leave: " + describe(sent));
            assertAll(
                () -> assertTrue(sent.get(0) instanceof Presence && ((Presence) sent.get(0)).getType() == Presence.Type.unavailable, "the leave is an unavailable presence: " + describe(sent)),
                () -> assertEquals(new JID(NORTH + "/Ada"), sent.get(0).getTo(), "the leave goes to the occupant's nickname in the joined room"),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), "the joining node regards the federation as over without waiting"),
                () -> assertTrue(h.room.nicknamesThrough(NORTH).isEmpty(), "with the federation over, the room lists no occupant of the peer"),
                () -> assertEquals(1, h.sentTo(NORTH).size(), "nothing more is sent to the peer afterwards, however long the room stays empty: " + describe(h.sentTo(NORTH))));
        }

        @Test
        @Tag("fmuc-R50")
        public void testJoiningNodeIgnoresTheConfirmationOfTheJoinedNode() {
            final MUCOccupant ada = h.federateWithNorth();
            h.localLeaves(ada);
            h.forget();

            h.receive(endNotice(NORTH, "<left/>"));

            assertAll(
                () -> assertTrue(h.sent().isEmpty(), "the joined node's confirmation that the joining room has left needs no answer: " + describe(h.sent())),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), "the room stays not federated"));
        }

        @Test
        @Tag("fmuc-R50")
        public void testJoinedNodeEndsTheFederationWhenTheLastOccupantOfTheJoiningNodeLeaves() {
            final String cy = h.acceptJoinFrom(WEST, "Cy");

            h.receive(h.peerLeave(WEST, "Cy", cy));

            assertEquals(1, h.sentTo(WEST).size(), "when the last occupant known through a joining node leaves, the joined node sends an end notice: " + describe(h.sentTo(WEST)));
            final Packet notice = h.sentTo(WEST).get(0);
            assertAll(
                () -> assertEquals(ROOM, notice.getFrom(), "an end notice comes from the room's bare address"),
                () -> assertEquals(WEST, notice.getTo(), "an end notice goes to the joining room's bare address"),
                () -> assertTrue(hasFmucChild(notice, "left"), "the end notice of a joined node carries 'left', which the published XEP defines"),
                () -> assertTrue(hasFmucChild(notice, "stop"), "every end notice carries 'stop'"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), "the joined node removes that federation"),
                () -> assertEquals(List.of("Cy"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "the occupant who left is removed"));
        }

        @Test
        @Tag("fmuc-R50")
        public void testJoinedNodeKeepsTheFederationWhileTheJoiningNodeHasAnOccupant() {
            final String cy = h.acceptJoinFrom(WEST, "Cy");
            h.receive(h.peerPresence(WEST, "Dee", DEE, ""));
            h.forget();

            h.receive(h.peerLeave(WEST, "Cy", cy));

            assertAll(
                () -> assertTrue(h.endNoticesTo(WEST).isEmpty(), "no end notice is sent while an occupant of the joining node is left: " + describe(h.sentTo(WEST))),
                () -> assertEquals(Phase.FEDERATED, inboundPhase(WEST), "the federation stands"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testAdministratorsStopOfTheOutboundFederationSendsLeavesThenAnEndNotice() {
            h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.localJoins("Bea");
            h.forget();

            h.handler.stopOutbound();

            final List<Packet> sent = h.stanzasTo(NORTH);
            assertEquals(3, sent.size(), "a joining node that ends a federation sends an unavailable presence for each contributed occupant and then an end notice: " + describe(sent));
            assertAll(
                () -> assertEquals(List.of("Ada", "Bea"), sent.subList(0, 2).stream().map(FMUCHandlerTest::nicknameOf).sorted().collect(Collectors.toList()), "one leave for each contributed occupant"),
                () -> assertTrue(sent.subList(0, 2).stream().allMatch(stanza -> stanza instanceof Presence && ((Presence) stanza).getType() == Presence.Type.unavailable), "the leaves are unavailable presences: " + describe(sent)),
                () -> assertTrue(isEndNotice(sent.get(2)), "the end notice comes last: " + describe(sent)),
                () -> assertEquals(ROOM, sent.get(2).getFrom(), "an end notice comes from the room's bare address"),
                () -> assertEquals(NORTH, sent.get(2).getTo(), "an end notice goes to the peer room's bare address"),
                () -> assertTrue(hasFmucChild(sent.get(2), "stop"), "every end notice carries 'stop'"),
                () -> assertFalse(hasFmucChild(sent.get(2), "left"), "'left' is what a joined node says"),
                () -> assertEquals(List.of("Ben"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "the other side's occupants are removed, which local occupants see as leaving"),
                () -> assertEquals(2, h.room.getOccupants().size(), "the room's own users stay"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testAdministratorsStopLeavesAJoiningNodeWaitingToJoinAgain() {
            h.federateWithNorth();

            h.handler.stopOutbound();
            final Phase afterStop = outboundPhase();
            h.forget();
            h.elapse(h.settings.get().retryInitial().plusSeconds(2));

            assertAll(
                () -> assertEquals(Phase.WAITING, afterStop, "a joining node whose federation an administrator stops is Waiting"),
                () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "a federation that an administrator stops may be re-established by the joining node's retry: " + describe(h.sent())));
        }

        @Test
        @Tag("fmuc-R51")
        public void testAdministratorsStopOfAJoinInProgressSendsAnEndNotice() {
            h.room.outboundPeer = NORTH;
            h.localJoins("Ada");
            h.forget();

            h.handler.stopOutbound();

            assertAll(
                () -> assertEquals(1, h.endNoticesTo(NORTH).size(), "a join in progress that an administrator stops is ended with an end notice: " + describe(h.sentTo(NORTH))),
                () -> assertEquals(Phase.WAITING, outboundPhase(), "the room is Waiting"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testAdministratorsStopOfAJoiningNodeSendsAnEndNoticeAndRemovesItsOccupants() {
            h.acceptJoinFrom(WEST, "Cy");
            h.acceptJoinFrom(EAST, "Eve");

            h.handler.stopInbound(WEST);

            assertEquals(1, h.sentTo(WEST).size(), "a joined node that ends a federation sends an end notice: " + describe(h.sentTo(WEST)));
            assertAll(
                () -> assertTrue(hasFmucChild(h.sentTo(WEST).get(0), "left") && hasFmucChild(h.sentTo(WEST).get(0), "stop"), "the end notice of a joined node carries 'left' and 'stop': " + describe(h.sentTo(WEST))),
                () -> assertEquals(ROOM, h.sentTo(WEST).get(0).getFrom(), "an end notice comes from the room's bare address"),
                () -> assertEquals(WEST, h.sentTo(WEST).get(0).getTo(), "an end notice goes to the joining room's bare address"),
                () -> assertEquals(List.of("Cy"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "the occupants of the stopped node are removed, and no others"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), "the stopped federation is forgotten"),
                () -> assertEquals(Phase.FEDERATED, inboundPhase(EAST), "the federation with the other node stands"),
                () -> assertTrue(h.endNoticesTo(EAST).isEmpty(), "the other node is sent no end notice"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testStoppingAllInboundFederationsEndsEachOfThem() {
            h.acceptJoinFrom(WEST, "Cy");
            h.acceptJoinFrom(EAST, "Eve");

            h.handler.stopInbound();

            assertAll(
                () -> assertEquals(1, h.endNoticesTo(WEST).size(), "each joining node is sent an end notice: " + describe(h.sent())),
                () -> assertEquals(1, h.endNoticesTo(EAST).size(), "each joining node is sent an end notice: " + describe(h.sent())),
                () -> assertEquals(List.of("Cy", "Eve"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).sorted().collect(Collectors.toList()), "the occupants of every joining node are removed"),
                () -> assertTrue(h.handler.getInboundFederations().stream().noneMatch(federation -> federation.getPhase() != Phase.NOT_FEDERATED), "no inbound federation is left"));
        }

        /**
         * The room under test is federated in both directions: it joined NORTH (which contributed Ben) with its local
         * occupant Ada, and WEST joined it with Cy.
         */
        private void federateBothWays() {
            h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.acceptJoinFrom(WEST, "Cy");
        }

        private void assertEndedInBothDirections(String cause) {
            final List<Packet> north = h.stanzasTo(NORTH);
            assertFalse(north.isEmpty(), cause + ": the joined room must be told");
            final List<Packet> leaves = north.subList(0, north.size() - 1);
            assertAll(
                () -> assertTrue(leaves.stream().allMatch(stanza -> stanza instanceof Presence && ((Presence) stanza).getType() == Presence.Type.unavailable), cause + ": before the end notice the joined room is sent unavailable presences and nothing else: " + describe(north)),
                () -> assertTrue(leaves.stream().anyMatch(stanza -> "Ada".equals(nicknameOf(stanza))), cause + ": the joined room is sent the leave of the local occupant: " + describe(north)),
                () -> assertTrue(isEndNotice(north.get(north.size() - 1)) && hasFmucChild(north.get(north.size() - 1), "stop"), cause + ": the end notice comes last: " + describe(north)),
                () -> assertEquals(1, h.endNoticesTo(NORTH).size(), cause + ": one end notice is sent to the joined room: " + describe(north)),
                () -> assertEquals(1, h.endNoticesTo(WEST).size(), cause + ": the joining room is sent an end notice: " + describe(h.sentTo(WEST))),
                () -> assertTrue(hasFmucChild(h.endNoticesTo(WEST).get(0), "left"), cause + ": the end notice of a joined node carries 'left'"),
                () -> assertEquals(List.of("Ben", "Cy"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).sorted().collect(Collectors.toList()), cause + ": the occupants of both other rooms are removed"),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), cause + ": no outbound federation is left"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), cause + ": no inbound federation is left"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testSwitchingFederationOffForTheRoomEndsEveryFederation() {
            federateBothWays();

            h.room.federationEnabled = false;
            h.handler.applyConfigurationChanges();

            assertEndedInBothDirections("federation switched off for the room");
        }

        @Test
        @Tag("fmuc-R51")
        public void testSwitchingFederationOffForTheServerEndsEveryFederation() {
            federateBothWays();

            FMUCTestHarness.setFmucEnabledForServer(false);
            h.handler.applyConfigurationChanges();

            assertEndedInBothDirections("federation switched off for the server");
        }

        @Test
        @Tag("fmuc-R51")
        public void testDestroyingTheRoomEndsEveryFederation() {
            federateBothWays();

            h.handler.stop();

            assertEndedInBothDirections("room destroyed");
        }

        @Test
        @Tag("fmuc-R51")
        public void testNoRetryFollowsAnEndThatLeavesNoFederationWanted() {
            federateBothWays();
            h.room.federationEnabled = false;
            h.handler.applyConfigurationChanges();
            h.forget();

            h.elapse(Duration.ofMinutes(10));

            assertTrue(h.sent().isEmpty(), "a room for which federation is off sends nothing: no retry and no probe: " + describe(h.sent()));
        }

        @Test
        @Tag("fmuc-R51")
        public void testChangingTheOutboundPeerEndsTheFederationAndJoinsTheNewPeer() {
            h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.room.outboundPeer = MEADOW;
            h.handler.applyConfigurationChanges();

            final List<Packet> north = h.stanzasTo(NORTH);
            assertAll(
                () -> assertEquals(2, north.size(), "the old peer is sent the leave of the contributed occupant and then an end notice: " + describe(north)),
                () -> assertTrue(isEndNotice(north.get(north.size() - 1)), "the end notice comes last: " + describe(north)),
                () -> assertEquals(List.of("Ben"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "the occupants of the old peer are removed"),
                () -> assertEquals(1, h.joinRequestsTo(MEADOW).size(), "the room has an occupant, so it asks to join the new peer: " + describe(h.sent())),
                () -> assertEquals(MEADOW, h.handler.getOutboundFederation().getPeer(), "the outbound federation is with the new peer"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testClearingTheOutboundPeerEndsTheFederation() {
            h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.room.outboundPeer = null;
            h.handler.applyConfigurationChanges();
            final int sentAtOnce = h.stanzasTo(NORTH).size();
            h.elapse(Duration.ofMinutes(5));

            assertAll(
                () -> assertEquals(2, sentAtOnce, "the old peer is sent the leave of the contributed occupant and then an end notice: " + describe(h.sentTo(NORTH))),
                () -> assertEquals(1, h.endNoticesTo(NORTH).size(), "one end notice is sent"),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), "a room without outbound peer has no outbound federation"),
                () -> assertTrue(h.joinRequestsTo(NORTH).isEmpty(), "a room without outbound peer never asks to join"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testTakingAJoiningNodeOffThePermittedListEndsItsFederation() {
            h.acceptJoinFrom(WEST, "Cy");
            h.acceptJoinFrom(EAST, "Eve");

            h.room.permittedNodes.remove(WEST);
            h.handler.applyConfigurationChanges();

            assertAll(
                () -> assertEquals(1, h.endNoticesTo(WEST).size(), "a joining node that is taken off the permitted list is sent an end notice: " + describe(h.sentTo(WEST))),
                () -> assertEquals(List.of("Cy"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "its occupants are removed"),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), "its federation is forgotten"),
                () -> assertEquals(Phase.FEDERATED, inboundPhase(EAST), "a node that is still permitted stays federated"),
                () -> assertTrue(h.endNoticesTo(EAST).isEmpty(), "a node that is still permitted is sent nothing"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testLastOccupantLeavingDuringAJoinSendsAnEndNotice() {
            h.room.outboundPeer = NORTH;
            final MUCOccupant ada = h.localJoins("Ada");
            h.forget();

            h.localLeaves(ada);
            final List<Packet> sentAtOnce = h.stanzasTo(NORTH);
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));
            h.elapse(Duration.ofMinutes(5));

            assertAll(
                () -> assertEquals(1, sentAtOnce.stream().filter(FMUCTestHarness::isEndNotice).count(), "when the last contributed occupant leaves while a join is in progress, the room sends an end notice: " + describe(sentAtOnce)),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), "the room is not federated, also when the answer arrives afterwards"),
                () -> assertTrue(h.room.admitted.isEmpty(), "an answer that arrives after the room gave up is not applied"),
                () -> assertTrue(h.joinRequestsTo(NORTH).isEmpty(), "an empty room does not ask to join again"));
        }

        @Test
        @Tag("fmuc-R51")
        public void testLastOccupantLeavingWhileWaitingSendsAnEndNoticeAndStopsTheRetries() {
            h.room.outboundPeer = NORTH;
            final MUCOccupant ada = h.localJoins("Ada");
            h.receive(refusal(NORTH, "No."));
            h.forget();

            h.localLeaves(ada);
            final long noticesAtOnce = h.endNoticesTo(NORTH).size();
            h.elapse(Duration.ofMinutes(5));

            assertAll(
                () -> assertEquals(1, noticesAtOnce, "when the last contributed occupant leaves while the room waits to retry, it sends an end notice: " + describe(h.sentTo(NORTH))),
                () -> assertEquals(Phase.NOT_FEDERATED, outboundPhase(), "the room is not federated"),
                () -> assertTrue(h.joinRequestsTo(NORTH).isEmpty(), "an empty room does not retry"));
        }

        // --- Receiving an end notice (R52, R53) -----------------------------------------------------------------------

        @ParameterizedTest
        @ValueSource(strings = {"<left/><stop/>", "<stop/>", "<left/>"})
        @Tag("fmuc-R52")
        public void testEndNoticeFromAJoiningNodeRemovesItsOccupantsAndForgetsTheFederation(String children) {
            h.acceptJoinFrom(WEST, "Cy");
            h.receive(h.peerPresence(WEST, "Dee", DEE, ""));
            h.acceptJoinFrom(EAST, "Eve");

            h.receive(endNotice(WEST, children));

            assertAll(
                () -> assertEquals(List.of("Cy", "Dee"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).sorted().collect(Collectors.toList()), "a joined node removes the occupants it knows through the sender of an end notice with " + children),
                () -> assertEquals(Phase.NOT_FEDERATED, inboundPhase(WEST), "a joined node forgets the federation"),
                () -> assertEquals(Phase.FEDERATED, inboundPhase(EAST), "the federation with another node stands"));
        }

        @Test
        @Tag("fmuc-R53")
        public void testJoinedNodeSendsNothingInReplyToAnEndNotice() {
            h.acceptJoinFrom(WEST, "Cy");

            h.receive(endNotice(WEST, "<stop/>"));

            assertTrue(h.sentTo(WEST).isEmpty(), "no stanza is sent in reply to an end notice: " + describe(h.sentTo(WEST)));
        }

        @Test
        @Tag("fmuc-R52")
        public void testEndNoticeMakesAJoiningNodeStopSendingAndJoinAgain() {
            final MUCOccupant ada = h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.receive(endNotice(NORTH, "<left/><stop/>"));
            final Phase afterNotice = outboundPhase();
            h.localSays(ada, "m1", "Is anyone there?");
            final List<Packet> sentBeforeRetry = h.stanzasTo(NORTH);
            h.elapse(h.settings.get().retryInitial().plusSeconds(2));

            assertAll(
                () -> assertEquals(Phase.WAITING, afterNotice, "a joining node that still has a contributed occupant is Waiting after an end notice"),
                () -> assertTrue(sentBeforeRetry.isEmpty(), "it stops sending to the peer: " + describe(sentBeforeRetry)),
                () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "it joins again after the retry interval: " + describe(h.sentTo(NORTH))),
                () -> assertEquals(1, h.room.getOccupants().stream().filter(occupant -> occupant.getFmucNode() == null).count(), "its own user stays in the room"));
        }

        @Test
        @Tag("fmuc-R53")
        public void testJoiningNodeSendsNothingInReplyToAnEndNotice() {
            h.federateWithNorth();

            h.receive(endNotice(NORTH, "<left/><stop/>"));

            assertTrue(h.sentTo(NORTH).isEmpty(), "no stanza is sent in reply to an end notice: the join that follows waits for the retry interval: " + describe(h.sentTo(NORTH)));
        }

        @Test
        @Tag("fmuc-R52")
        @Tag("fmuc-needs-R57")
        public void testJoiningNodeKeepsTheSendersOccupantsListedAfterAnEndNotice() {
            h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""));

            h.receive(endNotice(NORTH, "<left/><stop/>"));

            assertAll(
                () -> assertTrue(h.room.removed.isEmpty(), "a joining node that still has a contributed occupant keeps the sender's occupants listed: " + h.room.events),
                () -> assertEquals(List.of("Ben"), h.room.nicknamesThrough(NORTH), "the sender's occupant is still listed"));
        }

        @Test
        @Tag("fmuc-R52")
        public void testEndNoticeFromARoomThatIsNotFederatedIsIgnored() {
            h.room.permittedNodes.add(WEST);
            h.acceptJoinFrom(EAST, "Eve");

            h.receive(endNotice(WEST, "<left/><stop/>"));
            h.receive(endNotice(STRANGER, "<stop/>"));

            assertAll(
                () -> assertTrue(h.room.events.isEmpty(), "an end notice from a room that is not federated changes nothing: " + h.room.events),
                () -> assertTrue(h.sent().isEmpty(), "an end notice from a room that is not federated is not answered: " + describe(h.sent())),
                () -> assertEquals(Phase.FEDERATED, inboundPhase(EAST), "the federation with another node stands"));
        }

        @Test
        @Tag("fmuc-R52")
        public void testEndNoticeThatArrivesWhileAJoinIsInProgressIsIgnored() {
            h.room.outboundPeer = NORTH;
            h.localJoins("Ada");
            h.forget();

            h.receive(endNotice(NORTH, "<left/><stop/>"));
            final Phase afterNotice = outboundPhase();
            h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
            h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

            assertAll(
                () -> assertEquals(Phase.JOINING, afterNotice, "an end notice that arrives while a join is in progress is ignored"),
                () -> assertEquals(Phase.FEDERATED, outboundPhase(), "the join completes when its answer arrives"),
                () -> assertEquals(List.of("Ben"), h.room.nicknamesThrough(NORTH), "the answer is applied"));
        }

        @Test
        @Tag("fmuc-R52")
        public void testEndNoticeThatArrivesWhileWaitingIsIgnored() {
            h.room.outboundPeer = NORTH;
            h.localJoins("Ada");
            h.receive(refusal(NORTH, "No."));
            final Instant nextAttempt = h.handler.getOutboundFederation().getNextAttempt();
            h.forget();

            h.receive(endNotice(NORTH, "<left/><stop/>"));

            assertAll(
                () -> assertEquals(Phase.WAITING, outboundPhase(), "an end notice that arrives while the room waits to retry changes nothing"),
                () -> assertEquals(nextAttempt, h.handler.getOutboundFederation().getNextAttempt(), "the retry stays scheduled as it was"),
                () -> assertTrue(h.sent().isEmpty(), "nothing is sent in reply: " + describe(h.sent())));
        }

        // --- Stanzas from a room that is not federated (R48) ----------------------------------------------------------

        @Test
        @Tag("fmuc-R48")
        public void testStrayStanzaFromAPermittedRoomIsAnsweredWithAnEndNotice() {
            h.room.permittedNodes.add(WEST);

            h.receive(h.peerMessage(WEST, "Dee", DEE, "m-1", "Still there?", UUID.randomUUID().toString()));

            assertEquals(1, h.sent().size(), "an FMUC stanza from a permitted room that is not federated is answered with one end notice, so that the room joins again: " + describe(h.sent()));
            assertAll(
                () -> assertTrue(isEndNotice(h.sent().get(0)), "the answer is an end notice: " + describe(h.sent())),
                () -> assertEquals(ROOM, h.sent().get(0).getFrom(), "an end notice comes from the room's bare address"),
                () -> assertEquals(WEST, h.sent().get(0).getTo(), "an end notice goes to the bare address of the room that sent the stanza"),
                () -> assertTrue(h.room.events.isEmpty(), "the stray stanza itself is not processed: " + h.room.events));
        }

        @Test
        @Tag("fmuc-R48")
        public void testStrayPresenceFromAPermittedRoomIsAnsweredWithAnEndNotice() {
            h.room.permittedNodes.add(WEST);

            h.receive(h.peerPresence(WEST, "Dee", DEE, "<show>away</show>"));

            assertAll(
                () -> assertEquals(1, h.endNoticesTo(WEST).size(), "a presence update from a permitted room that is not federated is answered with an end notice: " + describe(h.sent())),
                () -> assertTrue(h.room.admitted.isEmpty(), "a presence without the 'muc' element from a room that is not federated is not a join: nobody is admitted"));
        }

        @Test
        @Tag("fmuc-R48")
        public void testStrayStanzaFromARoomThatIsNotPermittedIsIgnored() {
            h.room.permittedNodes.add(WEST);

            h.receive(h.peerMessage(STRANGER, "Mal", "mal@elsewhere.example/x", "m-1", "Hello?", UUID.randomUUID().toString()));

            assertAll(
                () -> assertTrue(h.sent().isEmpty(), "an FMUC stanza from a room that is neither permitted nor the outbound peer is ignored: nothing is sent to it: " + describe(h.sent())),
                () -> assertTrue(h.room.events.isEmpty(), "it is not processed: " + h.room.events));
        }

        @Test
        @Tag("fmuc-R48")
        public void testStrayStanzaFromTheOutboundPeerIsAnsweredWithAnEndNoticeWhenNoJoinIsWanted() {
            h.room.outboundPeer = NORTH;
            h.handler.applyConfigurationChanges();

            h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-1", "Hello?", UUID.randomUUID().toString()));

            assertAll(
                () -> assertEquals(1, h.endNoticesTo(NORTH).size(), "an FMUC stanza from the outbound peer, with which there is neither a federation nor a join in progress, is answered with an end notice: " + describe(h.sent())),
                () -> assertTrue(h.room.events.isEmpty(), "it is not processed: " + h.room.events));
        }

        @Test
        @Tag("fmuc-R48")
        public void testStrayStanzaFromTheOutboundPeerIsNotAnsweredWhileTheRoomAwaitsItsRetry() {
            h.room.outboundPeer = NORTH;
            h.localJoins("Ada");
            h.receive(refusal(NORTH, "No."));
            h.forget();

            h.receive(h.peerMessage(NORTH, "Ben", BEN, "m-1", "Hello?", UUID.randomUUID().toString()));

            assertAll(
                () -> assertTrue(h.endNoticesTo(NORTH).isEmpty(), "while a join awaits its retry, a stanza from the outbound peer is not answered with an end notice: the room is about to join anyway: " + describe(h.sent())),
                () -> assertTrue(h.room.events.isEmpty(), "the stanza is not processed: there is no federation: " + h.room.events));
        }
    }

    // @@NEXT@@
}
