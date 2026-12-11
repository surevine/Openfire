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
import org.xmpp.packet.JID;
import org.xmpp.packet.Packet;
import org.xmpp.packet.Presence;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.NORTH;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.START;
import static org.jivesoftware.openfire.muc.spi.FMUCTestHarness.describe;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the part of FMUC that synchronises a room with a peer when a federation is set up (R10): an answer to a join
 * request is assembled from the stanzas that the peer sends, completes on its subject, and is applied by difference
 * from what the room already shows. Some cases call the part directly; those of an answer that stalls (R13), and of the
 * identifier of each request (R7), go through the entry points of {@link FMUCHandler}.
 *
 * @author Matthew Vivian
 */
public class FMUCSynchroniserTest
{
    private static final String BEN = "ben@north.example/x";
    private static final String CY = "cy@north.example/x";
    private static final String DAN = "dan@north.example/x";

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

    private static List<String> nicknames(List<FMUCFakeRoom.Entry> entries) {
        return entries.stream().map(entry -> entry.nickname).collect(Collectors.toList());
    }

    /**
     * Hands a stanza from the outbound peer to the synchroniser, as the handler does while a join is in progress.
     */
    private void duringJoin(FMUCFederation outbound, String xml) {
        final Packet stanza = FMUCTestHarness.parse(xml);
        h.handler.synchroniser().processDuringJoin(outbound, stanza, FMUCStanzas.parse(stanza, h.now()));
    }

    @Test
    public void answerIsAppliedByDifference() {
        // Arrange: federated with NORTH, which listed Ben and Cy; an answer lists Ben, unchanged, and Dan.
        h.federateWithNorth(h.peerPresence(NORTH, "Ben", BEN, ""), h.peerPresence(NORTH, "Cy", CY, ""));
        final FMUCFederation outbound = h.handler.getOutboundFederation();
        final FMUCState.PendingAnswer answer = new FMUCState.PendingAnswer(FMUCTestHarness.localUser("Ada"), "Ada");
        answer.presences.put(new JID(BEN), FMUCTestHarness.presence(h.peerPresence(NORTH, "Ben", BEN, "")));
        answer.presences.put(new JID(DAN), FMUCTestHarness.presence(h.peerPresence(NORTH, "Dan", DAN, "")));
        h.forget();

        // Act
        h.handler.synchroniser().applyAnswer(outbound, answer, FMUCTestHarness.message(h.joinSubject(NORTH, "", START.minusSeconds(3600))), null);

        // Assert
        assertAll(
            () -> assertEquals(List.of("Dan"), nicknames(h.room.admitted), "only the occupant of the answer that the room does not list is admitted"),
            () -> assertEquals(List.of("Cy"), h.room.removed.stream().map(FMUCFakeRoom.Removal::nickname).collect(Collectors.toList()), "an occupant known through the peer that the answer does not list is removed"),
            () -> assertTrue(h.room.updated.isEmpty(), "an occupant whose presence did not change is not shown again: " + h.room.events),
            () -> assertEquals(List.of("Ben", "Dan"), h.room.nicknamesThrough(NORTH), "the room lists the peer's occupants as the answer states them"));
    }

    @Test
    public void answerAssembledAcrossStanzasCompletesOnTheSubject() {
        // Arrange: the room joins NORTH for Ada, so a join is in progress.
        h.room.outboundPeer = NORTH;
        h.localJoins("Ada");
        final FMUCFederation outbound = h.handler.getOutboundFederation();
        assertEquals(FMUCFederation.Phase.JOINING, outbound.getPhase(), "scenario: the room must be joining NORTH");
        h.forget();

        // Act: an occupant and a history message, which are kept aside
        duringJoin(outbound, h.peerPresence(NORTH, "Ben", BEN, ""));
        duringJoin(outbound, h.peerHistory(NORTH, "Ben", BEN, "h1", "Earlier", null, START.minusSeconds(60)));
        final FMUCFederation.Phase beforeSubject = outbound.getPhase();
        final List<String> admittedBeforeSubject = nicknames(h.room.admitted);
        final int givenBeforeSubject = h.room.given.size();

        // Act: the subject, which completes the answer
        duringJoin(outbound, h.joinSubject(NORTH, "", START.minusSeconds(3600)));

        // Assert
        assertAll(
            () -> assertEquals(FMUCFederation.Phase.JOINING, beforeSubject, "the join is not complete before the subject arrives"),
            () -> assertTrue(admittedBeforeSubject.isEmpty(), "nothing of the answer is applied before the subject arrives"),
            () -> assertEquals(0, givenBeforeSubject, "no history of the answer is given to the room before the subject arrives"),
            () -> assertEquals(FMUCFederation.Phase.FEDERATED, outbound.getPhase(), "the subject completes the join"),
            () -> assertEquals(List.of("Ben"), nicknames(h.room.admitted), "the occupant of the answer is admitted once the answer is complete"),
            () -> assertEquals(List.of("Earlier"), h.room.given.stream().map(given -> given.message().getBody()).collect(Collectors.toList()), "the history of the answer is given to the room once the answer is complete"));
    }

    /**
     * Lets the join of the harness's room time out: nothing more of its answer arrives for the join timeout.
     */
    private static void stall(FMUCTestHarness harness) {
        harness.elapse(harness.settings.get().joinTimeout().plusSeconds(2));
        assertEquals(FMUCFederation.Phase.WAITING, harness.handler.getOutboundFederation().getPhase(), "scenario: the join must have timed out");
    }

    @Test
    public void retriedJoinRequestHasAFreshId() {
        // Arrange: Ada joins with a presence that carries her client's id, and the room joins NORTH for her.
        h.room.outboundPeer = NORTH;
        final MUCOccupant ada = h.addLocalOccupant("Ada", "");
        final Presence withClientId = ada.getPresence();
        withClientId.setID("client-8");
        ada.setPresence(withClientId);
        h.handler.join(ada);
        h.handler.propagate(ada.getPresence(), ada);

        // Act: nothing answers, the join times out, and the room asks again once its probe of the link is answered.
        stall(h);
        h.elapseUntilProbeIsAnswered(NORTH, h.settings.get().retryInitial().plusSeconds(2));

        // Assert
        final List<Presence> requests = h.joinRequestsTo(NORTH);
        assertEquals(2, requests.size(), "scenario: the room must have asked twice: " + describe(requests));
        final String first = requests.get(0).getID();
        final String second = requests.get(1).getID();
        assertAll(
            () -> assertNotNull(first, "a join request must carry an id of its own"),
            () -> assertNotNull(second, "a repeated join request must carry an id of its own"),
            () -> assertNotEquals(first, second, "a repeated join request must not reuse the id of the request before it, or an answer to either could not be told apart"),
            () -> assertNotEquals("client-8", first, "a join request must not take the id of the presence that the occupant's client sent"));
    }

    @Test
    public void answerArrivingCompleteWhileWaitingToRejoinIsApplied() {
        // Arrange: the room asks to join NORTH, nothing arrives for the join timeout, and the room probes the link.
        h.room.outboundPeer = NORTH;
        h.localJoins("Ada");
        stall(h);
        assertNotNull(h.elapseUntilProbe(NORTH, h.settings.get().retryInitial().plusSeconds(2)), "scenario: the room must probe the link before it asks again");

        // Act: the whole answer to the request arrives at once, as when a silent link releases what it held.
        h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
        h.receive(h.peerHistory(NORTH, "Ben", BEN, "h1", "Earlier", null, START.minusSeconds(60)));
        h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));
        h.elapse(Duration.ofSeconds(2));

        // Assert
        assertAll(
            () -> assertEquals(FMUCFederation.Phase.FEDERATED, h.handler.getOutboundFederation().getPhase(), "a complete answer that arrives while the room waits to ask again must complete the join"),
            () -> assertEquals(List.of("Ben"), h.room.nicknamesThrough(NORTH), "the occupants of that answer must be listed"),
            () -> assertEquals(List.of("Earlier"), h.room.given.stream().map(given -> given.message().getBody()).collect(Collectors.toList()), "the history of that answer must be given to the room"),
            () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "the room must not ask again for an answer that it has: " + describe(h.joinRequestsTo(NORTH))));
    }

    @Test
    public void retryDiscardsAPartialAnswerOnlyWhenItStalled() {
        // Arrange: an answer of which Ben has arrived stalls; then Cy arrives: the answer moves again.
        h.room.outboundPeer = NORTH;
        h.localJoins("Ada");
        h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
        stall(h);
        h.receive(h.peerPresence(NORTH, "Cy", CY, ""));
        h.elapse(Duration.ofSeconds(2));
        final int requestsWhileItMoves = h.joinRequestsTo(NORTH).size();
        h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

        // Arrange, in a second room: an answer of which Ben has arrived stalls, and nothing more of it arrives before
        // the probe of the link is answered.
        final FMUCTestHarness stalled = new FMUCTestHarness();
        stalled.room.outboundPeer = NORTH;
        stalled.localJoins("Ada");
        stalled.receive(stalled.peerPresence(NORTH, "Ben", BEN, ""));
        stall(stalled);
        stalled.elapseUntilProbeIsAnswered(NORTH, stalled.settings.get().retryInitial().plusSeconds(2));
        stalled.receive(stalled.peerPresence(NORTH, "Cy", CY, ""));
        stalled.receive(stalled.joinSubject(NORTH, "", START.minusSeconds(3600)));

        // Assert
        assertAll(
            () -> assertEquals(1, requestsWhileItMoves, "the room must not ask again while the answer that stalled moves again: " + describe(h.joinRequestsTo(NORTH))),
            () -> assertEquals(FMUCFederation.Phase.FEDERATED, h.handler.getOutboundFederation().getPhase(), "the subject must complete the answer that moved again"),
            () -> assertEquals(List.of("Ben", "Cy"), h.room.nicknamesThrough(NORTH), "what arrived of the answer before it stalled must be kept with what arrived after"),
            () -> assertEquals(2, stalled.joinRequestsTo(NORTH).size(), "scenario: the room whose answer stayed stalled must ask again once its probe is answered"),
            () -> assertEquals(FMUCFederation.Phase.FEDERATED, stalled.handler.getOutboundFederation().getPhase(), "the answer to the new request must complete the join"),
            () -> assertEquals(List.of("Cy"), stalled.room.nicknamesThrough(NORTH), "a partial answer that stayed stalled until the room asked again must be discarded: only the new answer's occupants are listed"));
    }

    @Test
    public void joinDoesNotCompleteFromTheTailOfADiscardedAnswer() {
        // Arrange: the start of the answer (Ben and Cy) arrives, then nothing for the join timeout, and the room
        // probes the link.
        h.room.outboundPeer = NORTH;
        h.localJoins("Ada");
        h.receive(h.peerPresence(NORTH, "Ben", BEN, ""));
        h.receive(h.peerPresence(NORTH, "Cy", CY, ""));
        stall(h);
        assertNotNull(h.elapseUntilProbe(NORTH, h.settings.get().retryInitial().plusSeconds(2)), "scenario: the room must probe the link before it asks again");

        // Act: the tail of the same answer arrives, as from a peer that answers a request only once.
        h.receive(h.peerPresence(NORTH, "Dan", DAN, ""));
        h.elapse(Duration.ofSeconds(2));
        h.receive(h.peerHistory(NORTH, "Dan", DAN, "h1", "Earlier", null, START.minusSeconds(60)));
        h.receive(h.joinSubject(NORTH, "", START.minusSeconds(3600)));

        // Assert
        final FMUCFederation.Phase phase = h.handler.getOutboundFederation().getPhase();
        assertAll(
            () -> assertEquals(FMUCFederation.Phase.FEDERATED, phase, "the tail of the answer must complete the join of which the start was kept"),
            () -> assertEquals(List.of("Ben", "Cy", "Dan"), h.room.nicknamesThrough(NORTH), "a join must not complete from the tail of an answer without its start: the occupants that arrived before the stall must be listed"),
            () -> assertEquals(1, h.joinRequestsTo(NORTH).size(), "the room must not ask again while the answer arrives: " + describe(h.joinRequestsTo(NORTH))));
    }
}
