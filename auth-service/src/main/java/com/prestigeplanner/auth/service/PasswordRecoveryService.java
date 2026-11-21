package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.request.*;

public interface PasswordRecoveryService {
    void forgot(String email);

    void verify(VerifyOtpRequest request);

    void reset(ResetPasswordRequest request);

    /** A signed-in user replacing a password they still know; keeps the session the token names. */
    void change(java.util.UUID userId, ChangePasswordRequest request, String currentRefreshToken);
}
