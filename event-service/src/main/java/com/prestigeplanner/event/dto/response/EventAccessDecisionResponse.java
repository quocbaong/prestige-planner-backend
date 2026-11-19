package com.prestigeplanner.event.dto.response;
import java.time.Instant;
import java.util.UUID;
import com.prestigeplanner.event.dto.request.EventAccessDecisionRequest.Action;
public record EventAccessDecisionResponse(UUID eventId, Action action, boolean allowed, String reasonCode,
        String visibility, String ownerRef, String revision, Instant checkedAt) {}
