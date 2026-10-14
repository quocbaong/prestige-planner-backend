package com.prestigeplanner.user.service.impl;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.entity.UserProfile;
import com.prestigeplanner.user.repository.UserProfileRepository;
import com.prestigeplanner.user.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {
    private final UserProfileRepository users;

    @Override
    public UserResponse find(UUID id) {
        return users.find(id)
                .map(UserServiceImpl::toResponse)
                .orElseThrow(
                        () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    @Override
    public List<UserResponse> findAll() {
        return users.findAllProfiles().stream()
                .map(UserServiceImpl::toResponse)
                .toList();
    }

    @Override
    public UserResponse update(UUID id, UpdateProfileRequest request) {
        users.update(id, request);
        return find(id);
    }

    @Override
    public UserResponse updateVerification(UUID id, boolean verified) {
        users.updateVerified(id, verified);
        return find(id);
    }

    @Override
    public List<NotificationRecipientResponse> notificationRecipients(String target) {
        return users.notificationRecipients(target);
    }

    private static UserResponse toResponse(UserProfile profile) {
        return new UserResponse(
                profile.getId(),
                profile.getEmail(),
                profile.getFullName(),
                profile.getRole(),
                profile.getVerified(),
                profile.getPhone(),
                profile.getWebsite(),
                profile.getAddress());
    }
}
