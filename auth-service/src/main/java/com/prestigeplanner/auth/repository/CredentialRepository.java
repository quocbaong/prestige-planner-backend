package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.Credential;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

public interface CredentialRepository extends JpaRepository<Credential, UUID> {
    @Query("select (count(c) > 0) from Credential c where lower(c.email) = lower(:email)")
    boolean existsEmail(@Param("email") String email);

    @Query("select c from Credential c where lower(c.email) = lower(:email)")
    Optional<Credential> byEmail(@Param("email") String email);

    default Optional<Credential> byId(UUID id) {
        return findById(id);
    }

    default void insert(Credential credential) {
        save(credential);
    }

    @Modifying
    @Query("update Credential c set c.verified = true where lower(c.email) = lower(:email)")
    void verified(@Param("email") String email);

    /** Only an ATTENDEE is promoted, so an organizer can never be stripped of its events. */
    @Modifying
    @Query("update Credential c set c.role = :role where c.userId = :userId and c.role = 'ATTENDEE'")
    int promoteAttendee(@Param("userId") UUID userId, @Param("role") String role);

    @Modifying
    @Query("update Credential c set c.role = 'ATTENDEE' where c.userId = :userId and c.role in ('ORGANIZER', 'VENDOR')")
    int demoteToAttendee(@Param("userId") UUID userId);

    @Modifying
    @Query("update Credential c set c.active = :active where c.userId = :userId")
    void setActive(@Param("userId") UUID userId, @Param("active") boolean active);

    @Query("select (count(c) > 0) from Credential c, RefreshSession s where c.userId = s.userId and c.active = false and (s.tokenHash = :hash or s.tokenHash = :raw) and s.expiresAt > CURRENT_TIMESTAMP")
    boolean lockedForRefreshToken(@Param("hash") String hash, @Param("raw") String raw);

    @Modifying
    @Query("update Credential c set c.passwordHash = :hash where c.userId = :userId")
    void password(@Param("userId") UUID userId, @Param("hash") String hash);

    /**
     * Caches the profile name for later token signing.
     *
     * <p>{@code @Transactional} is required here, unlike its two neighbours: those are only ever
     * called from a {@code @Transactional} method, whereas this write-back runs in {@code login()},
     * which is deliberately not transactional. Without the annotation the update throws
     * {@code TransactionRequiredException}.
     */
    @Modifying
    @Transactional
    @Query("update Credential c set c.fullName = :name where c.userId = :userId")
    void fullName(@Param("userId") UUID userId, @Param("name") String name);
}
