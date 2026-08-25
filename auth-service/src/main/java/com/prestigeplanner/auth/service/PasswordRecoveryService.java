package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.request.*;

public interface PasswordRecoveryService {
    void forgot(String email);

    void verify(VerifyOtpRequest request);

    void reset(ResetPasswordRequest request);
}
