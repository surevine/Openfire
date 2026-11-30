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

import org.jivesoftware.openfire.event.ServerSessionEventListener;
import org.jivesoftware.openfire.muc.MUCRoom;
import org.jivesoftware.openfire.session.DomainPair;
import org.jivesoftware.openfire.session.LocalIncomingServerSession;
import org.jivesoftware.openfire.session.LocalOutgoingServerSession;
import org.jivesoftware.openfire.session.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xmpp.packet.JID;

import javax.annotation.Nonnull;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Tells the FMUC handlers of the rooms of one service that a server-to-server session closed, so that a Federated
 * federation with a room on a domain that the session served probes the link at once (R58).
 *
 * Only rooms that are in memory and have a deadline are looked at: a room with a Federated federation always has one,
 * as its link is probed when idle, so it is registered with the ticker (FMUCTicker). No room is loaded from the
 * database. Each room is handled as the other FMUC entry points of the service handle it: its lock is taken, the room
 * is looked up in memory, its handler is called, and a change is made visible to the cluster before the lock is
 * released. The probe itself is only queued while the lock is held; it is sent by the FMUC send executor.
 *
 * With FMUC switched off for the server, nothing is done: not even the session is read.
 *
 * @author Matthew Vivian
 */
final class FederationServerSessionListener implements ServerSessionEventListener
{
    private static final Logger Log = LoggerFactory.getLogger(FederationServerSessionListener.class);

    private final String serviceDomain;
    private final Supplier<Collection<JID>> roomsWithDeadlines;
    private final Function<String, Lock> lockOfRoom;
    private final Function<String, MUCRoom> roomInMemory;
    private final Consumer<MUCRoom> sync;

    /**
     * Creates a listener for the rooms of one service.
     *
     * @param serviceDomain the domain of the service, for example conference.example.org.
     * @param roomsWithDeadlines the bare addresses of the rooms of the server that have an FMUC deadline.
     * @param lockOfRoom returns the lock of a room of the service, by name.
     * @param roomInMemory returns a room of the service that is in memory, by name, or null; never loads one.
     * @param sync makes the changes to a room visible to other cluster nodes.
     */
    FederationServerSessionListener(@Nonnull final String serviceDomain,
                                    @Nonnull final Supplier<Collection<JID>> roomsWithDeadlines,
                                    @Nonnull final Function<String, Lock> lockOfRoom,
                                    @Nonnull final Function<String, MUCRoom> roomInMemory,
                                    @Nonnull final Consumer<MUCRoom> sync)
    {
        this.serviceDomain = serviceDomain;
        this.roomsWithDeadlines = roomsWithDeadlines;
        this.lockOfRoom = lockOfRoom;
        this.roomInMemory = roomInMemory;
        this.sync = sync;
    }

    @Override
    public void sessionCreated(final Session session) {
        // Nothing to do: a new session needs no probe.
    }

    @Override
    public void sessionDestroyed(final Session session) {
        if (!FMUCHandler.FMUC_ENABLED.getValue()) {
            return;
        }
        final Set<String> domains = domainsOf(session);
        if (domains.isEmpty()) {
            return;
        }
        final Collection<String> roomNames = new ArrayList<>();
        for (final JID room : roomsWithDeadlines.get()) {
            if (room.getNode() != null && serviceDomain.equals(room.getDomain())) {
                roomNames.add(room.getNode());
            }
        }
        for (final String roomName : roomNames) {
            try {
                serverSessionClosed(roomName, domains);
            } catch (final RuntimeException e) {
                Log.warn("An exception occurred while telling room '{}' of service '{}' that a server-to-server session for {} closed.", roomName, serviceDomain, domains, e);
            }
        }
    }

    private void serverSessionClosed(@Nonnull final String roomName, @Nonnull final Set<String> domains) {
        final Lock lock = lockOfRoom.apply(roomName);
        lock.lock();
        try {
            final MUCRoom room = roomInMemory.apply(roomName);
            if (room == null) {
                return;
            }
            boolean changed = false;
            for (final String domain : domains) {
                changed |= room.getFmucHandler().serverSessionClosed(domain);
            }
            if (changed) {
                // Ensure that other cluster nodes see the changes applied by the method above.
                sync.accept(room);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the remote domains that a server-to-server session served: for an incoming session, every domain that
     * it was validated for (a server can authenticate several, such as its own domain and that of its conference
     * service, on one session); for an outgoing session, the remote domain of every domain pair it carried. A session
     * of another cluster node is not read, as that would ask the other node synchronously; its closing is seen on the
     * node that held the connection.
     *
     * @param session a session that closed.
     * @return the remote domains, possibly none.
     */
    @Nonnull
    static Set<String> domainsOf(final Session session) {
        final Set<String> domains = new HashSet<>();
        if (session instanceof LocalIncomingServerSession incoming) {
            domains.addAll(incoming.getValidatedDomains());
        } else if (session instanceof LocalOutgoingServerSession outgoing) {
            for (final DomainPair pair : outgoing.getOutgoingDomainPairs()) {
                domains.add(pair.getRemote());
            }
        }
        return domains;
    }
}
