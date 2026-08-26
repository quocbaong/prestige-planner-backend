package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.entity.UserProfile;

import java.util.Optional;
import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

public interface UserProfileRepositoryCustom {
    Optional<UserProfile> find(UUID id);

    void create(UUID id, String email, String role, boolean verified);

    void updateVerified(UUID id, boolean verified);

    void update(UUID id, UpdateProfileRequest request);
    List<NotificationRecipientResponse> notificationRecipients(String target);
}
