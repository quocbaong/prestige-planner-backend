package com.prestigeplanner.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Entity
@Table(name = "auth_credentials")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Credential {
    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "email")
    private String email;

    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "role")
    private String role;

    @Column(name = "is_verified")
    private boolean verified;

    @Column(name = "is_active")
    private boolean active;

    /**
     * Read-through cache of the profile's fullName, owned by this service so that signing a token
     * never needs a call to user-service. Written at registration and refreshed at each login; null
     * for accounts that predate V6 until their next one.
     */
    @Column(name = "full_name")
    private String fullName;
}
