package com.prestigeplanner.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ChangePasswordRequest {
    @NotBlank private String currentPassword;

    // bcrypt ignores everything past 72 bytes, and newer encoders refuse it outright.
    @NotBlank
    @Size(min = 6, max = 72)
    private String newPassword;
}
