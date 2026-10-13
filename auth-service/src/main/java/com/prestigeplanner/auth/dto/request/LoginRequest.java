package com.prestigeplanner.auth.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LoginRequest {
    @NotBlank @Email private String email;

    @NotBlank private String password;

    /**
     * Whether the browser should keep the session after it is closed. Absent means false: persistence
     * is opt-in, so a client that has never heard of this field cannot end up with a seven-day cookie
     * it did not ask for. A mobile client gets its token in the body and has no cookie to make
     * persistent, so it can leave the flag unset.
     */
    private boolean rememberMe;
}
