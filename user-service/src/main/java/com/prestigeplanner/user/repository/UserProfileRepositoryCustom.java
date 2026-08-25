package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.entity.UserProfile;

import java.util.Optional;
import java.util.UUID;

public interface UserProfileRepositoryCustom {
    Optional<UserProfile> find(UUID id);

    void create(UUID id, String email, String role, boolean verified);

    void updateVerified(UUID id, boolean verified);

    void update(UUID id, UpdateProfileRequest request);
}
