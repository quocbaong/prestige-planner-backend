package com.prestigeplanner.auth.repository;

import com.prestigeplanner.auth.entity.Credential;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    @Modifying
    @Query("update Credential c set c.passwordHash = :hash where c.userId = :userId")
    void password(@Param("userId") UUID userId, @Param("hash") String hash);
}
