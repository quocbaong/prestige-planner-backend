package com.prestigeplanner.auth.service.impl;

import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PasswordRecoveryServiceImpl implements PasswordRecoveryService {
    private final AuthApplicationService auth;

    @Override
    public void forgot(String email) {
        auth.forgotPassword(email);
    }

    @Override
    public void verify(VerifyOtpRequest request) {
        auth.verifyResetOtp(request);
    }

    @Override
    public void reset(ResetPasswordRequest request) {
        auth.resetPassword(request);
    }

    @Override
    public void change(java.util.UUID userId, ChangePasswordRequest request, String currentRefreshToken) {
        auth.changePassword(userId, request, currentRefreshToken);
    }
}
