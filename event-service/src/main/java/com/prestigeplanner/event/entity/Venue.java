package com.prestigeplanner.event.entity;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "venues")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Venue {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "organizer_id")
    private UUID organizerId;

    @Column(name = "name")
    private String name;

    @Column(name = "address")
    private String address;

    @Column(name = "city")
    private String city;

    @Column(name = "capacity")
    private int capacity;

    @Column(name = "image_url")
    private String imageUrl;

    @Column(name = "blueprint_url")
    private String blueprintUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "seat_map_json", columnDefinition = "jsonb")
    private JsonNode seatMapJson;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
