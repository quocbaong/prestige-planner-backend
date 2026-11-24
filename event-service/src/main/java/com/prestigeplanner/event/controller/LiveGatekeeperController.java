package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.LiveSessionHeartbeatRequest;
import com.prestigeplanner.event.dto.response.JoinMeetingResponse;
import com.prestigeplanner.event.dto.response.LiveEventAccessResponse;
import com.prestigeplanner.event.service.LiveGatekeeperService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/live-events")
@RequiredArgsConstructor
public class LiveGatekeeperController {
    private final LiveGatekeeperService gatekeeper;

    @GetMapping("/{eventId}/access-check")
    public LiveEventAccessResponse checkAccess(
            @PathVariable UUID eventId,
            @RequestParam(required = false) String sessionId,
            @RequestParam(defaultValue = "false") boolean forceKick,
            Authentication authentication) {
        String email = Identity.email(authentication);
        return gatekeeper.checkAccess(eventId, email, sessionId, forceKick);
    }

    @PostMapping("/{eventId}/join-meeting")
    public JoinMeetingResponse joinMeeting(
            @PathVariable UUID eventId,
            @RequestParam(required = false) String sessionId,
            @RequestParam(defaultValue = "false") boolean forceKick,
            HttpServletRequest request,
            Authentication authentication) {
        String email = Identity.email(authentication);
        String deviceInfo = request.getHeader("User-Agent");
        String ipAddress = request.getRemoteAddr();
        return gatekeeper.joinMeeting(eventId, email, sessionId, deviceInfo, ipAddress, forceKick);
    }

    @PostMapping("/{eventId}/heartbeat")
    public Map<String, Object> heartbeat(
            @PathVariable UUID eventId,
            @RequestBody LiveSessionHeartbeatRequest request,
            Authentication authentication) {
        String email = Identity.email(authentication);
        boolean ok = gatekeeper.heartbeat(eventId, email, request != null ? request.sessionId() : null);
        return Map.of("success", ok);
    }
}
