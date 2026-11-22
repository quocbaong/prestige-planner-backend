package com.prestigeplanner.user.service;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

public interface UserService {
    record BankAccount(@NotBlank @Size(max = 100) String bankName,
                       @NotBlank @Size(max = 30) String bankAccount,
                       @NotBlank @Size(max = 200) String bankOwner) { }

    BankAccount findBankAccount(UUID userId, String role);
    BankAccount updateBankAccount(UUID userId, String role, BankAccount account);

    UserResponse find(UUID id);
    List<UserResponse> findAll();

    UserResponse update(UUID id, UpdateProfileRequest request);
    UserResponse updateVerification(UUID id, boolean verified);
    List<NotificationRecipientResponse> notificationRecipients(String target);
}
