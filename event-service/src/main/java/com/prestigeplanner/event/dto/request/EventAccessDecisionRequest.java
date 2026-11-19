package com.prestigeplanner.event.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public class EventAccessDecisionRequest {
    public enum Action { RAG_READ_PUBLIC, KNOWLEDGE_MANAGE }
    @NotNull private UUID eventId;
    @NotNull private Action action;
    private String actingUserRef;
    private boolean actorProvided;

    public UUID eventId() { return eventId; }
    public Action action() { return action; }
    public String actingUserRef() { return actingUserRef; }
    public void setEventId(UUID eventId) { this.eventId = eventId; }
    public void setAction(Action action) { this.action = action; }
    @JsonSetter public void setActingUserRef(String value) { actingUserRef = value; actorProvided = true; }
    @AssertTrue public boolean isValidActor() {
        return action == null || (action == Action.RAG_READ_PUBLIC ? !actorProvided
                : actorProvided && actingUserRef != null && !actingUserRef.isBlank());
    }
    @JsonAnySetter public void rejectUnknown(String name, Object value) { throw new IllegalArgumentException("Unknown field"); }
}
