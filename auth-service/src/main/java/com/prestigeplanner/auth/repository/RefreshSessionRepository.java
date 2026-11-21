package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.RefreshSession;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshSessionRepository extends JpaRepository<RefreshSession, UUID> {
    default void create(UUID id, UUID userId, String hash, Instant expiresAt, boolean remembered) {
        save(
                RefreshSession.builder()
                        .id(id)
                        .userId(userId)
                        .tokenHash(hash)
                        .expiresAt(expiresAt)
                        .createdAt(Instant.now())
                        .remembered(remembered)
                        .build());
    }

    /**
     * The live session the presented token names, or empty when it is unknown, revoked or expired.
     *
     * <p>Returns the row rather than the user id because refresh() has to re-issue the same kind of
     * cookie it was handed, and the only record of which kind that was lives on this row.
     */
    @Query(
            "select s from RefreshSession s where (s.tokenHash = :hash or s.tokenHash ="
                    + " :legacyRaw) and s.revoked = false and s.expiresAt > CURRENT_TIMESTAMP")
    Optional<RefreshSession> validSession(
            @Param("hash") String hash, @Param("legacyRaw") String legacyRaw);

    @Query("select (count(s) > 0) from RefreshSession s where s.userId = :userId and s.revoked = false and s.expiresAt > CURRENT_TIMESTAMP")
    boolean hasActiveSession(@Param("userId") UUID userId);

    @Modifying
    @Query(
            "update RefreshSession s set s.revoked = true, s.revokedAt = CURRENT_TIMESTAMP where"
                    + " s.tokenHash in (:hash, :legacyRaw)")
    void revokeToken(@Param("hash") String hash, @Param("legacyRaw") String legacyRaw);

    @Modifying
    @Query(
            "update RefreshSession s set s.revoked = true, s.revokedAt = CURRENT_TIMESTAMP where"
                    + " s.userId = :userId and s.revoked = false")
    void revokeUser(@Param("userId") UUID userId);

    /** Every live session of the user except the one the given token names: the device making the change. */
    @Modifying
    @Query(
            "update RefreshSession s set s.revoked = true, s.revokedAt = CURRENT_TIMESTAMP where"
                    + " s.userId = :userId and s.revoked = false and s.tokenHash not in (:hash, :legacyRaw)")
    void revokeUserExcept(
            @Param("userId") UUID userId, @Param("hash") String hash, @Param("legacyRaw") String legacyRaw);
}
