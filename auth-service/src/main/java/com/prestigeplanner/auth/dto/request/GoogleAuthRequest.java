package com.prestigeplanner.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GoogleAuthRequest {
    @NotBlank(message = "idToken is required")
    private String idToken;

    private String role;
    /** Same meaning as on password login: false keeps the refresh cookie to this browser session. */
    private boolean rememberMe;

    /** Callers that predate rememberMe get a session-scoped cookie, which is the field's default. */
    public GoogleAuthRequest(String idToken, String role) {
        this(idToken, role, false);
    }
}
