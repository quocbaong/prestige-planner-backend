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

import java.time.Instant;

@Entity
@Table(name = "auth_signing_keys")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthSigningKey {
    @Id
    @Column(name = "key_id")
    private String keyId;

    @Column(name = "algorithm")
    private String algorithm;

    @Column(name = "private_key_pkcs8")
    private String privateKeyPkcs8;

    @Column(name = "public_key_x509")
    private String publicKeyX509;

    @Column(name = "active")
    private boolean active;

    @Column(name = "created_at")
    private Instant createdAt;
}
