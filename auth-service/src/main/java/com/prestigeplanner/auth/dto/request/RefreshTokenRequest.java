package com.prestigeplanner.auth.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefreshTokenRequest {
    /**
     * No {@code @NotBlank} here on purpose. The refresh endpoint accepts this token or a cookie, so
     * "missing" is not a validation failure but one of the two normal shapes of the request;
     * {@code TokenController} decides what an empty pair means and answers 401 for it.
     */
    private String refreshToken;
}
