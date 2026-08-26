package com.prestigeplanner.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_profiles")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserProfile {
    @Id
    @Column(name = "user_id")
    private UUID id;

    @Column(name = "email")
    private String email;

    @Transient private String fullName;

    @Column(name = "role")
    private String role;

    @Column(name = "is_verified")
    private Boolean verified;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Transient private String phone;

    @Transient private String website;

    @Transient private String address;
}
