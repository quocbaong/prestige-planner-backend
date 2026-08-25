package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.AuthSigningKey;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;

public interface SigningKeyRepository extends JpaRepository<AuthSigningKey, String> {
    @Query("select k from AuthSigningKey k where k.active = true")
    List<AuthSigningKey> findAllActive();

    default List<String[]> active() {
        return findAllActive().stream()
                .map(
                        key ->
                                new String[] {
                                    key.getKeyId(), key.getPrivateKeyPkcs8(), key.getPublicKeyX509()
                                })
                .toList();
    }

    default void insert(String keyId, String privateKey, String publicKey) {
        if (!existsById(keyId)) {
            save(
                    AuthSigningKey.builder()
                            .keyId(keyId)
                            .algorithm("RS256")
                            .privateKeyPkcs8(privateKey)
                            .publicKeyX509(publicKey)
                            .active(true)
                            .createdAt(Instant.now())
                            .build());
        }
    }
}
