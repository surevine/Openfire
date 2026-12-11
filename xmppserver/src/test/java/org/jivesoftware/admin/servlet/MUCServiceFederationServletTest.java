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
package org.jivesoftware.admin.servlet;

import org.jivesoftware.openfire.muc.spi.FMUCServiceSettings;
import org.jivesoftware.openfire.muc.spi.FMUCServiceSettings.Timing;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.servlet.RequestDispatcher;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link MUCServiceFederationServlet}, the FMUC settings page of a group chat service: what it accepts
 * as a duration and a peer domain, and that it changes nothing without the page's CSRF token.
 *
 * @author Matthew Vivian
 */
public class MUCServiceFederationServletTest
{
    private static MUCServiceFederationServlet.TimingForm timings(final Map<String, String> parameters) {
        return MUCServiceFederationServlet.TimingForm.fromRequest(MUCServiceFederationServlet.SERVICE_PREFIX, parameters::get);
    }

    @Test
    @Tag("fmuc-R86")
    public void blankFieldsLeaveTheirSettingsUnset() {
        // Act
        final MUCServiceFederationServlet.TimingForm form = timings(Map.of("service_JOIN_TIMEOUT", "  ", "service_LINK_TIMEOUT", ""));

        // Assert
        assertAll(
            () -> assertEquals(Map.of(), form.getErrors(), "a blank field is not an error: it leaves the setting to the next level"),
            () -> assertEquals(Map.of(), form.toDurations(), "a blank field must set nothing"));
    }

    @Test
    @Tag("fmuc-R86")
    public void durationsAreWholeSecondsWithinTheBounds() {
        // Arrange
        final Map<String, String> parameters = new HashMap<>();
        parameters.put("service_JOIN_TIMEOUT", "1");
        parameters.put("service_RETRY_INITIAL", "0");
        parameters.put("service_RETRY_MAX", "86400");
        parameters.put("service_CONFIRM_DELAY", "86401");
        parameters.put("service_PROBE_INTERVAL", "-5");
        parameters.put("service_PROBE_TIMEOUT", "1.5");
        parameters.put("service_LINK_TIMEOUT", "soon");

        // Act
        final MUCServiceFederationServlet.TimingForm form = timings(parameters);

        // Assert
        assertAll(
            () -> assertNull(form.getErrors().get("JOIN_TIMEOUT"), "one second, the minimum, is accepted"),
            () -> assertNull(form.getErrors().get("RETRY_MAX"), "one day, the maximum, is accepted"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_DURATION, form.getErrors().get("RETRY_INITIAL"), "zero is refused"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_DURATION, form.getErrors().get("CONFIRM_DELAY"), "more than a day is refused"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_DURATION, form.getErrors().get("PROBE_INTERVAL"), "a negative number is refused"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_DURATION, form.getErrors().get("PROBE_TIMEOUT"), "a fraction of a second is refused"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_DURATION, form.getErrors().get("LINK_TIMEOUT"), "text is refused"),
            () -> assertEquals(5, form.getErrors().size(), "only the values outside the bounds are refused"));
    }

    @Test
    @Tag("fmuc-R86")
    public void longestRetryIntervalShorterThanTheFirstIsRefused() {
        // Act
        final MUCServiceFederationServlet.TimingForm form = timings(Map.of("service_RETRY_INITIAL", "60", "service_RETRY_MAX", "30"));

        // Assert
        assertEquals(MUCServiceFederationServlet.ERROR_RETRY, form.getErrors().get("RETRY_MAX"), "the longest retry interval cannot be shorter than the first, when both are set together");
    }

    @Test
    @Tag("fmuc-R86")
    public void acceptedFormGivesItsDurations() {
        // Act
        final MUCServiceFederationServlet.TimingForm form = timings(Map.of("service_PROBE_TIMEOUT", " 120 ", "service_LINK_TIMEOUT", "60"));

        // Assert
        assertEquals(Map.of(Timing.PROBE_TIMEOUT, Duration.ofSeconds(120), Timing.LINK_TIMEOUT, Duration.ofSeconds(60)), form.toDurations(),
            "the values entered must be the durations saved, in seconds");
    }

    @Test
    @Tag("fmuc-R86")
    public void peerFormChecksTheDomainAndNeedsASetting() {
        // Act
        final MUCServiceFederationServlet.PeerForm good = MUCServiceFederationServlet.PeerForm.fromRequest(
            Map.of("peerDomain", " Conference.South.Example ", "peer_PROBE_TIMEOUT", "120")::get);
        final MUCServiceFederationServlet.PeerForm address = MUCServiceFederationServlet.PeerForm.fromRequest(
            Map.of("peerDomain", "room@conference.south.example", "peer_PROBE_TIMEOUT", "120")::get);
        final MUCServiceFederationServlet.PeerForm empty = MUCServiceFederationServlet.PeerForm.fromRequest(
            Map.of("peerDomain", "conference.south.example")::get);

        // Assert
        assertAll(
            () -> assertTrue(good.isValid(), "a domain and one setting are accepted: " + good.getErrors()),
            () -> assertEquals("conference.south.example", good.getDomain(), "the domain is kept in lower case"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_DOMAIN, address.getErrors().get(MUCServiceFederationServlet.FIELD_PEER_DOMAIN), "an address is not a domain"),
            () -> assertEquals(MUCServiceFederationServlet.ERROR_NO_SETTING, empty.getErrors().get(MUCServiceFederationServlet.FIELD_PEER_DOMAIN), "an override that sets nothing is refused: removing it is the way to clear it"));
    }

    @Test
    @Tag("fmuc-R85")
    public void listOfPresenceExtensionsThatCannotBeStoredIsRefused() {
        // Act
        final String error = MUCServiceFederationServlet.validateStrippedPresenceExtensions("http://jabber.org/protocol/muc#user");
        final String accepted = MUCServiceFederationServlet.validateStrippedPresenceExtensions("http://jabber.org/protocol/caps");

        // Assert
        assertAll(
            () -> assertEquals(MUCServiceFederationServlet.ERROR_STRIP, error, "a list naming the room's own elements is refused"),
            () -> assertNull(accepted, "a list of client extensions is accepted"));
    }

    @Test
    @Tag("fmuc-R86")
    public void postWithoutTheCsrfTokenChangesNothing() throws Exception {
        // Arrange
        final FMUCServiceSettings settings = mock(FMUCServiceSettings.class);
        when(settings.getServiceDefaults()).thenReturn(Map.of());
        when(settings.getPeerOverrides()).thenReturn(new java.util.TreeMap<>());
        when(settings.getStrippedPresenceExtensions()).thenReturn("");
        final MUCServiceFederationServlet servlet = new MUCServiceFederationServlet(name -> true, name -> settings);
        final HttpServletRequest request = mock(HttpServletRequest.class);
        final HttpServletResponse response = mock(HttpServletResponse.class);
        when(request.getParameter("mucname")).thenReturn("conference");
        when(request.getParameter("action")).thenReturn("removePeer");
        when(request.getParameter("peerDomain")).thenReturn("conference.south.example");
        when(request.getParameter("csrf")).thenReturn("forged");
        when(request.getRequestDispatcher(anyString())).thenReturn(mock(RequestDispatcher.class));

        // Act
        servlet.doPost(request, response);

        // Assert
        verify(settings, never().description("nothing may be removed without the page's CSRF token")).removePeerOverride(anyString());
        verify(settings, never().description("nothing may be saved without the page's CSRF token")).setServiceDefaults(anyMap());
        verify(request, times(1).description("the page is shown again, with the CSRF error")).setAttribute(eq("errors"), eq(Map.of("csrf", "global.csrf.failed")));
        verify(response, never().description("a refused post is not redirected as if it succeeded")).sendRedirect(any());
    }
}
