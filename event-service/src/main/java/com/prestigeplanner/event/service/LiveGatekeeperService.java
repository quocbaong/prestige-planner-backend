package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.response.JoinMeetingResponse;
import com.prestigeplanner.event.dto.response.LiveEventAccessResponse;

import java.util.UUID;

public interface LiveGatekeeperService {
    LiveEventAccessResponse checkAccess(UUID eventId, String userEmail, String sessionId, boolean forceKick);
    JoinMeetingResponse joinMeeting(UUID eventId, String userEmail, String sessionId, String deviceInfo, String ipAddress, boolean forceKick);
    boolean heartbeat(UUID eventId, String userEmail, String sessionId);
}
