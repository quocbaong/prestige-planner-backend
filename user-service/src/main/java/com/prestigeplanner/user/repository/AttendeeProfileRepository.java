package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.AttendeeProfile;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface AttendeeProfileRepository extends JpaRepository<AttendeeProfile, UUID> {
    boolean existsByUserId(UUID userId);

    Optional<AttendeeProfile> findByUserId(UUID userId);

    default void create(UUID userId, String displayName) {
        if (!existsByUserId(userId)) {
            save(
                    AttendeeProfile.builder()
                            .id(UUID.randomUUID())
                            .userId(userId)
                            .displayName(displayName)
                            .build());
        }
    }
}
