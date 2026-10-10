package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.response.GoogleUserClaims;

public interface GoogleTokenVerifier {
    GoogleUserClaims verify(String idToken);
}
