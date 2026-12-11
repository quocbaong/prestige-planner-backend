package com.prestigeplanner.user.dto.response;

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

    private String status;

    private Boolean isVerified;

    private String phone;

    private String website;

    private String address;

    private String taxCode;

    private String representative;

    private String category;

    private java.time.LocalDate dob;

    private String gender;

    private String interests;

    private String department;

    private String bio;

    private java.time.Instant createdAt;

    private java.time.Instant updatedAt;
}
