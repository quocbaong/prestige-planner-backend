package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.request.*;

public interface RegistrationService {
    void register(RegisterRequest request);

    void verify(VerifyOtpRequest request);

    void resend(String email);
}
