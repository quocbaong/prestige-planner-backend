package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.OrganizerProfile;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrganizerProfileRepository extends JpaRepository<OrganizerProfile, UUID> {
    boolean existsByUserId(UUID userId);

    Optional<OrganizerProfile> findByUserId(UUID userId);

    default void create(UUID userId, String companyName) {
        if (!existsByUserId(userId)) {
            save(
                    OrganizerProfile.builder()
                            .id(UUID.randomUUID())
                            .userId(userId)
                            .companyName(companyName)
                            .build());
        }
    }
}
