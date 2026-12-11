<%@ page contentType="text/html; charset=UTF-8" %>
<%--
  -
  - Copyright (C) 2004-2008 Jive Software, 2020-2026 Ignite Realtime Foundation. All rights reserved.
  -
  - Licensed under the Apache License, Version 2.0 (the "License");
  - you may not use this file except in compliance with the License.
  - You may obtain a copy of the License at
  -
  -     http://www.apache.org/licenses/LICENSE-2.0
  -
  - Unless required by applicable law or agreed to in writing, software
  - distributed under the License is distributed on an "AS IS" BASIS,
  - WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  - See the License for the specific language governing permissions and
  - limitations under the License.
--%>

<%@ page import="java.net.URLEncoder,
                 java.nio.charset.StandardCharsets,
                 java.util.*,
                 java.util.concurrent.locks.Lock,
                 java.util.stream.Collectors,
                 org.jivesoftware.openfire.muc.MUCRoom,
                 org.jivesoftware.openfire.muc.MultiUserChatService,
                 org.jivesoftware.openfire.muc.spi.FMUCConfigurationCheck,
                 org.jivesoftware.openfire.muc.spi.FMUCMode,
                 org.jivesoftware.openfire.muc.spi.FMUCServiceCoordinator,
                 org.jivesoftware.openfire.muc.spi.FMUCServiceSettings,
                 org.jivesoftware.openfire.muc.spi.RoomFederationForm,
                 org.jivesoftware.util.CookieUtils,
                 org.jivesoftware.util.ParamUtils,
                 org.jivesoftware.util.StringUtils,
                 org.slf4j.LoggerFactory,
                 org.xmpp.packet.JID"
         errorPage="error.jsp"
%>
<%@ taglib uri="http://java.sun.com/jsp/jstl/core" prefix="c"%>
<%@ taglib uri="http://java.sun.com/jsp/jstl/fmt" prefix="fmt" %>
<%@ taglib uri="http://java.sun.com/jsp/jstl/functions" prefix="fn" %>
<%@ taglib uri="admin" prefix="admin" %>
<jsp:useBean id="webManager" class="org.jivesoftware.util.WebManager" />
<% webManager.init(request, response, session, application, out); %>

<%  // Get parameters
    final JID roomJID = new JID(ParamUtils.getParameter(request,"roomJID"));
    final String roomName = roomJID.getNode();
    final String outboundJoinPeerString = ParamUtils.getParameter(request, "roomconfig_fmuc_outbound_jid", true);
    // Null when the form does not include the field, which leaves the list of permitted rooms unchanged.
    final String permittedRoomsString = request.getParameter("roomconfig_fmuc_inbound_jids");
    final boolean fmucEnabled = ParamUtils.getBooleanParameter(request, "fmuc-enabled");
    // The room's own setting for kicks announced by federated rooms (R87): blank for the service's setting. Null when the
    // form does not include the field, which leaves the setting unchanged.
    final String remoteKicksString = request.getParameter("fmuc-remote-kicks");
    String stopSessionString = ParamUtils.getParameter(request,"stopSession", true);
    JID stopSession = null;
    boolean stopRequested = stopSessionString != null && !stopSessionString.isEmpty();
    if (stopRequested) {
        try {
            stopSession = new JID(stopSessionString).asBareJID();
        } catch (IllegalArgumentException e) {
            stopSession = null;
        }
    }

    Cookie csrfCookie = CookieUtils.getCookie(request, "csrf");
    String csrfParam = ParamUtils.getParameter(request, "csrf");
    boolean save = ParamUtils.getBooleanParameter(request,"save");

    Map<String, String> errors = new LinkedHashMap<>();

    if (save || stopRequested) {
        if (csrfCookie == null || csrfParam == null || !csrfCookie.getValue().equals(csrfParam)) {
            save = false;
            stopRequested = false;
            errors.put("csrf", "CSRF Failure!");
        }
    }
    // Settings are changed, and a federation is stopped, only by a form that is posted.
    if ((save || stopRequested) && !"POST".equalsIgnoreCase(request.getMethod())) {
        save = false;
        stopRequested = false;
        errors.put("csrf", "Not a POST request");
    }
    csrfParam = StringUtils.randomString(15);
    CookieUtils.setCookie(request, response, "csrf", csrfParam, -1);
    pageContext.setAttribute("csrf", csrfParam);

    // Load the room object
    final MultiUserChatService service = webManager.getMultiUserChatManager().getMultiUserChatService(roomJID);
    MUCRoom room = service.getChatRoom(roomName);
    if (room == null) {
        // The requested room name does not exist so return to the list of the existing rooms
        response.sendRedirect("muc-room-summary.jsp?roomJID="+URLEncoder.encode(roomJID.toBareJID(), StandardCharsets.UTF_8));
        return;
    }
    final String roomParam = URLEncoder.encode(room.getJID().toBareJID(), StandardCharsets.UTF_8);
    // Null for a service that has no FMUC coordinator, whose rooms do not federate.
    final FMUCServiceCoordinator fmuc = FMUCServiceCoordinator.of(service);

    if (stopRequested)
    {
        // An administrator's stop (R71): the federation ends now, and a joining room may re-establish it (R14). The room's
        // lock is held, as for any other change to the room's federation.
        boolean stoppedSomething = false;
        if (stopSession != null) {
            final Lock lock = service.getChatRoomLock(roomName);
            lock.lock();
            try {
                stoppedSomething = fmuc != null && fmuc.stopFederation(room, stopSession);
                if (stoppedSomething) {
                    service.syncChatRoom(room);
                }
            } finally {
                lock.unlock();
            }
        }
        if (stoppedSomething) {
            webManager.logEvent("Stopped the FMUC federation of MUC room " + roomName + " with " + stopSession, null);
            response.sendRedirect("muc-room-federation.jsp?closeSuccess=true&roomJID=" + roomParam);
        } else {
            response.sendRedirect("muc-room-federation.jsp?closeError=true&roomJID=" + roomParam);
        }
        return;
    }

    if (save)
    {
        // Validate input (R70)
        final RoomFederationForm form = RoomFederationForm.parse(room.getJID(), outboundJoinPeerString, permittedRoomsString, room.getFmucInboundNodes());
        errors.putAll(form.getErrors());
        final Boolean remoteKicks = remoteKicksString == null || remoteKicksString.isEmpty() ? null : Boolean.valueOf("true".equals(remoteKicksString));
        if (remoteKicksString != null && !remoteKicksString.isEmpty() && !"true".equals(remoteKicksString) && !"false".equals(remoteKicksString)) {
            errors.put("remote_kicks", null);
        }
        if (remoteKicks != null && roomName.length() > FMUCServiceSettings.MAX_ROOM_NAME_LENGTH) {
            errors.put("remote_kicks_room_name", null);
        }

        // Apply changes (if there are no errors)
        if ( errors.isEmpty() ) {
            final Lock lock = service.getChatRoomLock(roomName);
            lock.lock();
            try {
                room.setFmucEnabled(fmucEnabled);
                room.setFmucOutboundNode(form.getOutboundPeer());
                room.setFmucOutboundMode(FMUCMode.MasterMaster); // We currently do not support another mode than master-master.
                if (form.getPermittedRooms() != null) {
                    room.setFmucInboundNodes(form.getPermittedRooms());
                }
                if (remoteKicksString != null && roomName.length() <= FMUCServiceSettings.MAX_ROOM_NAME_LENGTH) {
                    FMUCServiceSettings.of(service.getServiceName()).setRoomRemoteKicks(roomName, remoteKicks);
                }
                if (fmuc != null) {
                    fmuc.applyConfigurationChanges(room);
                }
                room.saveToDB();
                service.syncChatRoom(room);
            } catch ( Exception e ) {
                LoggerFactory.getLogger("muc-room-federation.jsp").warn("An exception occurred while trying to apply an FMUC config change to room {}", roomJID, e );
                errors.put( "fmuchandler", e.getMessage() );
            } finally {
                lock.unlock();
            }
        }

        if ( errors.isEmpty() ) {
            // Log the event
            final Set<JID> permitted = room.getFmucInboundNodes();
            webManager.logEvent("Updated FMUC settings for MUC room "+roomName, "FMUC enabled = " + room.isFmucEnabled()
                + ",\noutbound peer = "+(room.getFmucOutboundNode() == null ? "(none)" :room.getFmucOutboundNode())
                + ",\noutbound mode = "+(room.getFmucOutboundMode() == null ? "(none)" :room.getFmucOutboundMode())
                + ",\npermitted rooms = "+(permitted == null || permitted.isEmpty() ? "(none)" : permitted.stream().map(JID::toString).collect(Collectors.joining(", ")))
                + ",\nkicks from federated rooms = "+(remoteKicksString == null ? "(unchanged)" : remoteKicks == null ? "(service setting)" : remoteKicks));
            response.sendRedirect("muc-room-federation.jsp?success=true&roomJID=" + roomParam);
            return;
        }
    }

    final Set<JID> permittedRooms = room.getFmucInboundNodes();
    pageContext.setAttribute( "killSwitchEnabled", !FMUCServiceCoordinator.FMUC_ENABLED.getValue() );
    // The settings that keep the room from federating, each with what to change (R89).
    pageContext.setAttribute( "configurationWarnings", FMUCConfigurationCheck.of(room) );
    // The room's maximum counts only the occupants that join it on this server (R79).
    final long directOccupants = room.getOccupants().stream().filter(occupant -> !occupant.isRemoteFmuc()).count();
    pageContext.setAttribute( "directOccupants", directOccupants );
    pageContext.setAttribute( "federatedOccupants", room.getOccupantsCount() - directOccupants );
    final Boolean roomRemoteKicks = roomName.length() > FMUCServiceSettings.MAX_ROOM_NAME_LENGTH ? null : FMUCServiceSettings.of(service.getServiceName()).getRoomRemoteKicks(roomName);
    pageContext.setAttribute( "roomRemoteKicks", roomRemoteKicks == null ? "" : roomRemoteKicks.toString() );
    pageContext.setAttribute( "errors", errors );
    pageContext.setAttribute( "room", room );
    pageContext.setAttribute( "roomJIDBare", roomJID.toBareJID() );
    pageContext.setAttribute( "fmucOutboundJID", room.getFmucOutboundNode() == null ? "" : room.getFmucOutboundNode().toString());
    pageContext.setAttribute( "fmucInboundJIDs", permittedRooms == null ? "" : permittedRooms.stream().map(JID::toString).collect(Collectors.joining("\n")));
    pageContext.setAttribute( "federations", fmuc == null ? List.of() : fmuc.getFederationStatus(room) );
    pageContext.setAttribute( "unavailableReason", fmuc == null ? null : fmuc.getUnavailableReason(room) );
%>

<html>
<head>
    <title><fmt:message key="muc.room.federation.title"/></title>
    <meta name="subPageID" content="muc-room-federation"/>
    <meta name="extraParams" content="<%= "roomJID="+URLEncoder.encode(roomJID.toBareJID(), StandardCharsets.UTF_8) %>"/>
</head>
<body>

<p>
    <fmt:message key="muc.room.federation.info" />
</p>

<!-- Display success report, but only if there were no errors. -->
<c:if test="${param.success and empty errors}">
    <admin:infoBox type="success">
        <fmt:message key="muc.room.federation.saved_successfully"/>
    </admin:infoBox>
</c:if>
<c:if test="${param.closeSuccess and empty errors}">
    <admin:infoBox type="success">
        <fmt:message key="muc.room.federation.stop_success"/>
    </admin:infoBox>
</c:if>

<c:if test="${killSwitchEnabled}">
    <admin:infoBox type="warning">
        <fmt:message key="muc.room.federation.experimental_warning" />
    </admin:infoBox>
</c:if>

<c:forEach var="warning" items="${configurationWarnings}">
    <admin:infoBox type="warning">
        <fmt:message key="${warning.key}" />
    </admin:infoBox>
</c:forEach>

<c:if test="${room.fmucEnabled and room.maxUsers gt 0}">
    <admin:infoBox type="info">
        <fmt:message key="muc.room.federation.max_users_local_only"><fmt:param value="${room.maxUsers}"/></fmt:message>
    </admin:infoBox>
</c:if>

<c:if test="${param.closeError}">
    <admin:infoBox type="warning">
        <fmt:message key="muc.room.federation.stop_error"/>
    </admin:infoBox>
</c:if>

<c:forEach var="err" items="${errors}">
    <admin:infobox type="error">
        <c:choose>
            <c:when test="${err.key eq 'csrf'}"><fmt:message key="global.csrf.failed" /></c:when>
            <c:when test="${fn:startsWith(err.key, 'outbound_') or fn:startsWith(err.key, 'permitted_') or fn:startsWith(err.key, 'remote_kicks')}">
                <fmt:message key="muc.room.federation.error.${err.key}"><fmt:param value="${fn:escapeXml(err.value)}"/></fmt:message>
            </c:when>
            <c:otherwise>
                <c:if test="${not empty err.value}">
                    <fmt:message key="admin.error"/>: <c:out value="${err.value}"/>
                </c:if>
                (<c:out value="${err.key}"/>)
            </c:otherwise>
        </c:choose>
    </admin:infobox>
</c:forEach>

<div class="jive-table">
    <div class="jive-table">
        <table>
            <thead>
            <tr>
                <th scope="col"><fmt:message key="muc.room.edit.form.room_id" /></th>
                <th scope="col"><fmt:message key="muc.room.edit.form.users" /></th>
                <th scope="col"><fmt:message key="muc.room.edit.form.on" /></th>
                <th scope="col"><fmt:message key="muc.room.edit.form.modified" /></th>
            </tr>
            </thead>
            <tbody>
            <tr>
                <td>
                    <c:out value="${room.name}"/>
                </td>
                <td>
                    <c:choose>
                        <c:when test="${room.occupantsCount eq 0}">
                            <c:out value="${room.occupantsCount}"/>
                            <c:if test="${room.maxUsers gt 0}">
                                / <c:out value="${room.maxUsers}"/>
                            </c:if>
                        </c:when>
                        <c:otherwise>
                            <c:url var="mucroomoccupantslink" value="muc-room-occupants.jsp">
                                <c:param name="roomJID" value="${roomJIDBare}"/>
                            </c:url>
                            <a href="${mucroomoccupantslink}">
                                <c:out value="${directOccupants}"/>
                                <c:if test="${room.maxUsers gt 0}">
                                    / <c:out value="${room.maxUsers}"/>
                                </c:if>
                            </a>
                            <c:if test="${federatedOccupants gt 0}">
                                <fmt:message key="muc.room.federation.occupants_through_federation"><fmt:param value="${federatedOccupants}"/></fmt:message>
                            </c:if>
                        </c:otherwise>
                    </c:choose>
                </td>
                <td>
                    <fmt:formatDate value="${room.creationDate}" dateStyle="medium" timeStyle="short"/>
                </td>
                <td>
                    <fmt:formatDate value="${room.modificationDate}" dateStyle="medium" timeStyle="short"/>
                </td>
            </tr>
            </tbody>
        </table>
    </div>
</div>

<br>

<form action="muc-room-federation.jsp" method="post">
    <input type="hidden" name="roomJID" value="${fn:escapeXml(roomJIDBare)}">
    <input type="hidden" name="csrf" value="${fn:escapeXml(csrf)}">
    <input type="hidden" name="save" value="true">

<fmt:message key="muc.room.federation.form.boxtitle" var="formboxtitle"/>
<admin:contentBox title="${formboxtitle}">

    <p><fmt:message key="muc.room.federation.form.descr" /></p>

    <table>
        <tr>
            <td colspan="2"><input type="checkbox" name="fmuc-enabled" id="fmuc-enabled" ${room.fmucEnabled ? 'checked' : ''}/> <label for="fmuc-enabled"><fmt:message key="muc.room.federation.form.enabled"/></label></td>
        </tr>
        <tr>
            <td><label for="roomconfig_fmuc_outbound_jid"><fmt:message key="muc.room.federation.form.outbound_jid" /></label>:</td>
            <td><input name="roomconfig_fmuc_outbound_jid" id="roomconfig_fmuc_outbound_jid" value="${fn:escapeXml(fmucOutboundJID)}" type="text" size="40"></td>
        </tr>
        <tr>
            <td style="vertical-align: top"><label for="roomconfig_fmuc_inbound_jids"><fmt:message key="muc.room.federation.form.inbound_jids" /></label>:</td>
            <td>
                <textarea name="roomconfig_fmuc_inbound_jids" id="roomconfig_fmuc_inbound_jids" rows="5" cols="40"><c:out value="${fmucInboundJIDs}"/></textarea>
                <br><fmt:message key="muc.room.federation.form.inbound_jids.descr" />
            </td>
        </tr>
        <tr>
            <td style="vertical-align: top"><label for="fmuc-remote-kicks"><fmt:message key="muc.room.federation.form.remote_kicks" /></label>:</td>
            <td>
                <select name="fmuc-remote-kicks" id="fmuc-remote-kicks">
                    <option value="" ${roomRemoteKicks eq '' ? 'selected' : ''}><fmt:message key="muc.room.federation.form.remote_kicks.service" /></option>
                    <option value="true" ${roomRemoteKicks eq 'true' ? 'selected' : ''}><fmt:message key="muc.room.federation.form.remote_kicks.on" /></option>
                    <option value="false" ${roomRemoteKicks eq 'false' ? 'selected' : ''}><fmt:message key="muc.room.federation.form.remote_kicks.off" /></option>
                </select>
                <br><fmt:message key="muc.room.federation.form.remote_kicks.descr" />
            </td>
        </tr>
    </table>

</admin:contentBox>

<input type="submit" name="Submit" value="<fmt:message key="global.save_changes" />">

</form>

<br>

<p>
    <fmt:message key="muc.room.federation.state.descr" />
</p>

<c:choose>
<c:when test="${not empty unavailableReason}">
<admin:infoBox type="warning">
    <c:out value="${unavailableReason}"/>
</admin:infoBox>
</c:when>
<c:otherwise>

<div class="jive-table">
    <table>
        <thead>
        <tr>
            <th scope="col"><fmt:message key="muc.room.federation.state.peer" /></th>
            <th scope="col"><fmt:message key="muc.room.federation.state.direction" /></th>
            <th scope="col"><fmt:message key="muc.room.federation.state.state" /></th>
            <th scope="col"><fmt:message key="muc.room.federation.state.last_received" /></th>
            <th scope="col"><fmt:message key="muc.room.federation.state.cause" /></th>
            <th scope="col"><fmt:message key="muc.room.federation.state.next_attempt" /></th>
            <th scope="col"><fmt:message key="muc.room.federation.state.occupants" /></th>
            <th scope="col"><fmt:message key="global.stop" /></th>
        </tr>
        </thead>
        <tbody>
        <c:if test="${empty federations}">
        <tr>
            <td colspan="8"><fmt:message key="muc.room.federation.state.none" /></td>
        </tr>
        </c:if>
        <c:forEach var="federation" items="${federations}">
        <tr>
            <td><c:out value="${federation.peer}"/></td>
            <td>
                <c:choose>
                    <c:when test="${federation.outbound}"><fmt:message key="muc.room.federation.state.outbound" /></c:when>
                    <c:otherwise><fmt:message key="muc.room.federation.state.inbound" /></c:otherwise>
                </c:choose>
            </td>
            <td><fmt:message key="muc.room.federation.state.${federation.state}" /></td>
            <td>
                <c:choose>
                    <c:when test="${empty federation.secondsSinceLastReceived}"><fmt:message key="muc.room.federation.state.never" /></c:when>
                    <c:otherwise><fmt:message key="muc.room.federation.state.seconds_ago"><fmt:param value="${federation.secondsSinceLastReceived}"/></fmt:message></c:otherwise>
                </c:choose>
            </td>
            <td>
                <c:if test="${not empty federation.lastCauseKey}">
                    <fmt:message key="${federation.lastCauseKey}">
                        <c:forEach var="detail" items="${federation.lastCauseParameters}"><fmt:param value="${fn:escapeXml(detail)}"/></c:forEach>
                    </fmt:message>
                </c:if>
            </td>
            <td>
                <c:if test="${not empty federation.secondsUntilNextAttempt}">
                    <fmt:message key="muc.room.federation.state.seconds_from_now"><fmt:param value="${federation.secondsUntilNextAttempt}"/></fmt:message>
                </c:if>
            </td>
            <td><c:out value="${federation.occupants}"/></td>
            <td style="width: 1%; text-align: center; border-right:1px #ccc solid;">
                <form action="muc-room-federation.jsp" method="post" style="margin: 0">
                    <input type="hidden" name="roomJID" value="${fn:escapeXml(roomJIDBare)}">
                    <input type="hidden" name="csrf" value="${fn:escapeXml(csrf)}">
                    <input type="hidden" name="stopSession" value="${fn:escapeXml(federation.peer)}">
                    <input type="image" src="images/delete-16x16.gif" alt="<fmt:message key="global.stop" />" title="<fmt:message key="muc.room.federation.state.stop" />">
                </form>
            </td>
        </tr>
        </c:forEach>
        </tbody>
    </table>
</div>
</c:otherwise>
</c:choose>

</body>
</html>
