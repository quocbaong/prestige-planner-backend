package com.prestigeplanner.event.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "event_online_configs")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventOnlineConfig {
    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "platform")
    private String platform;

    @Column(name = "meeting_url")
    private String meetingUrl;

    @Column(name = "meeting_id")
    private String meetingId;

    @Column(name = "passcode")
    private String passcode;

    @Column(name = "access_instructions")
    private String accessInstructions;

    @Column(name = "opens_minutes_before")
    private Integer opensMinutesBefore;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
