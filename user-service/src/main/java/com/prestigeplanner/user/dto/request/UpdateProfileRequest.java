package com.prestigeplanner.user.dto.request;

import jakarta.validation.constraints.Size;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateProfileRequest {
    // A null field keeps the stored value; the sizes match the columns, so an over-long value is a
    // 400 here instead of a 500 from the database.
    @Size(max = 200) private String fullName;

    @Size(max = 20) private String phone;

    @Size(max = 500) private String website;

    @Size(max = 1000) private String address;

    // Organizer
    @Size(max = 20) private String taxCode;

    @Size(max = 200) private String representative;

    @Size(max = 200) private String category;

    // Attendee, and Admin, whose personal profile is an attendee_profiles row
    private LocalDate dob;

    @Size(max = 20) private String gender;

    @Size(max = 1000) private String interests;

    @Size(max = 200) private String department;

    // Both roles: organizer_profiles.bio and attendee_profiles.bio
    @Size(max = 2000) private String bio;
}
