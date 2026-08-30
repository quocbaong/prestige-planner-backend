package com.prestigeplanner.auth.service.impl;

import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class RegistrationServiceImpl implements RegistrationService {
    private final AuthApplicationService auth;

    @Override
    public void register(RegisterRequest request) {
        auth.register(request);
    }

    @Override
    public void verify(VerifyOtpRequest request) {
        auth.verifyOtp(request);
    }

    @Override
    public void resend(String email) {
        auth.resendOtp(email);
    }
}
