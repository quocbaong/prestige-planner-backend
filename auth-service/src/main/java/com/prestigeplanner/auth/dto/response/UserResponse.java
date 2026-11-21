package com.prestigeplanner.auth.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserResponse {
    private UUID id;

    private String email;

    private String fullName;

    private String role;

    private Boolean isVerified;

    private String phone;

    private String website;

    private String address;

    // Passed through from user-service unchanged, so the login response carries the whole profile the
    // forms edit; without them a fresh sign-in showed the fields empty again.
    private String taxCode;

    private String representative;

    private String category;

    private java.time.LocalDate dob;

    private String gender;

    private String interests;

    private String department;

    private String bio;
}
