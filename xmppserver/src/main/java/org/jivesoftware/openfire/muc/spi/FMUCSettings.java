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

import java.time.Duration;

/**
 * The durations and limits that govern the federations of a room.
 *
 * @param joinTimeout how long a joining node waits for a complete answer to a join request.
 * @param retryInitial the interval after which a failed join is first tried again.
 * @param retryMax the longest interval between two attempts to join.
 * @param confirmDelay how long after sending a stanza a probe is sent to confirm that it arrived.
 * @param probeInterval how long nothing may be received from the peer before a probe is sent.
 * @param probeTimeout how long a probe may go unanswered before the link is regarded as failed.
 * @param linkTimeout how long the occupants of a peer stay listed after a failure or an end notice.
 * @param holdAndRepeat true when stanzas are held until confirmed and repeated after a failure.
 * @param maxUnconfirmed the largest number of stanzas that is held for repeating.
 * @author Matthew Vivian
 */
record FMUCSettings(Duration joinTimeout, Duration retryInitial, Duration retryMax, Duration confirmDelay, Duration probeInterval, Duration probeTimeout, Duration linkTimeout, boolean holdAndRepeat, int maxUnconfirmed)
{
    /**
     * Returns the default settings.
     *
     * @return the default settings.
     */
    static FMUCSettings defaults() {
        return new FMUCSettings(
            Duration.ofSeconds(30),
            Duration.ofSeconds(5),
            Duration.ofMinutes(1),
            Duration.ofSeconds(5),
            Duration.ofMinutes(5),
            Duration.ofSeconds(30),
            Duration.ofSeconds(10),
            false,
            500
        );
    }

    /**
     * Returns the settings as the system properties of the server set them, kept within bounds (see
     * {@link #withinBounds()}).
     *
     * @return the settings in effect.
     */
    static FMUCSettings fromProperties() {
        final Boolean holdAndRepeat = FMUCHandler.HOLD_AND_REPEAT.getValue();
        final Integer maxUnconfirmed = FMUCHandler.MAX_UNCONFIRMED.getValue();
        return new FMUCSettings(
            FMUCHandler.JOIN_TIMEOUT.getValue(),
            FMUCHandler.RETRY_INITIAL.getValue(),
            FMUCHandler.RETRY_MAX.getValue(),
            FMUCHandler.CONFIRM_DELAY.getValue(),
            FMUCHandler.PROBE_INTERVAL.getValue(),
            FMUCHandler.PROBE_TIMEOUT.getValue(),
            FMUCHandler.LINK_TIMEOUT.getValue(),
            Boolean.TRUE.equals(holdAndRepeat),
            maxUnconfirmed == null ? defaults().maxUnconfirmed() : maxUnconfirmed
        ).withinBounds();
    }

    /**
     * The shortest duration that any setting takes. Deadlines are acted on once a second, so nothing shorter has an
     * effect, and a zero or negative value would make a node retry or fail on every tick.
     */
    static final Duration MIN_DURATION = Duration.ofSeconds(1);

    /**
     * The longest duration that any setting takes: long enough for any link, and short enough that adding it to the
     * current time can never overflow.
     */
    static final Duration MAX_DURATION = Duration.ofDays(1);

    /**
     * The largest number of stanzas that a federation may be set to hold for repeating (R74). The held stanzas are
     * also limited by their total size (FMUCFederation.MAX_HELD_CHARACTERS).
     */
    static final int MAX_UNCONFIRMED_LIMIT = 10_000;

    /**
     * Returns these settings with every duration between {@link #MIN_DURATION} and {@link #MAX_DURATION}, and the
     * maximum retry interval no shorter than the initial one, and between one and {@link #MAX_UNCONFIRMED_LIMIT} stanzas
     * held for repeating. A missing
     * duration takes its default.
     *
     * @return the settings within bounds.
     */
    FMUCSettings withinBounds() {
        final FMUCSettings d = defaults();
        final Duration initial = bound(retryInitial, d.retryInitial);
        final Duration max = bound(retryMax, d.retryMax);
        return new FMUCSettings(
            bound(joinTimeout, d.joinTimeout),
            initial,
            max.compareTo(initial) < 0 ? initial : max,
            bound(confirmDelay, d.confirmDelay),
            bound(probeInterval, d.probeInterval),
            bound(probeTimeout, d.probeTimeout),
            bound(linkTimeout, d.linkTimeout),
            holdAndRepeat,
            Math.min(MAX_UNCONFIRMED_LIMIT, Math.max(1, maxUnconfirmed))
        );
    }

    private static Duration bound(final Duration value, final Duration defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value.compareTo(MIN_DURATION) < 0) {
            return MIN_DURATION;
        }
        return value.compareTo(MAX_DURATION) > 0 ? MAX_DURATION : value;
    }
}
