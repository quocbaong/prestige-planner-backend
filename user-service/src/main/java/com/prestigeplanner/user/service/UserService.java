package com.prestigeplanner.user.service;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;

import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

public interface UserService {
    UserResponse find(UUID id);

    UserResponse update(UUID id, UpdateProfileRequest request);
    List<NotificationRecipientResponse> notificationRecipients(String target);
}
