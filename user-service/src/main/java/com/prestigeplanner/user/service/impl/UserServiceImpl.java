package com.prestigeplanner.user.service.impl;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.entity.UserProfile;
import com.prestigeplanner.user.repository.UserProfileRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.VendorProfileRepository;
import com.prestigeplanner.user.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {
    private final UserProfileRepository users;
    private final OrganizerProfileRepository organizers;
    private final VendorProfileRepository vendors;

    @Override
    @Transactional(readOnly = true)
    public BankAccount findBankAccount(UUID userId, String role) {
        if ("VENDOR".equals(role)) {
            return vendors.findByUserId(userId)
                    .map(p -> new BankAccount(p.getBankName(), p.getBankAccount(), p.getBankOwner()))
                    .orElseGet(() -> new BankAccount(null, null, null));
        }
        var profile = organizers.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizer profile not found"));
        return new BankAccount(profile.getBankName(), profile.getBankAccount(), profile.getBankOwner());
    }

    @Override
    @Transactional
    public BankAccount updateBankAccount(UUID userId, String role, BankAccount account) {
        String bankName = account.bankName().trim();
        String bankAccount = account.bankAccount().trim();
        String bankOwner = account.bankOwner().trim();
        if ("VENDOR".equals(role)) {
            vendors.create(userId);
            vendors.updateBankAccount(userId, bankName, bankAccount, bankOwner);
            return new BankAccount(bankName, bankAccount, bankOwner);
        }
        if (organizers.updateBankAccount(userId, bankName, bankAccount, bankOwner) != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Organizer profile not found");
        return new BankAccount(bankName, bankAccount, bankOwner);
    }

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
        return UserResponse.builder()
                .id(profile.getId())
                .email(profile.getEmail())
                .fullName(profile.getFullName())
                .role(profile.getRole())
                .status(profile.getStatus())
                .isVerified(profile.getVerified())
                .phone(profile.getPhone())
                .website(profile.getWebsite())
                .address(profile.getAddress())
                .taxCode(profile.getTaxCode())
                .representative(profile.getRepresentative())
                .category(profile.getCategory())
                .dob(profile.getDob())
                .gender(profile.getGender())
                .interests(profile.getInterests())
                .department(profile.getDepartment())
                .bio(profile.getBio())
                .createdAt(profile.getCreatedAt())
                .updatedAt(profile.getUpdatedAt())
                .build();
    }
}
