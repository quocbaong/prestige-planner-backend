package com.prestigeplanner.ticket.service;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class ServiceCredentialValidator {
    private final byte[] expected;

    public ServiceCredentialValidator(Environment environment) {
        expected =
                environment
                        .getProperty(
                                "prestigeplanner.ticket.compatibility-token",
                                "local-phase6-ticket-token")
                        .getBytes(StandardCharsets.UTF_8);
    }

    public void validate(String actual) {
        if (actual == null
                || !MessageDigest.isEqual(expected, actual.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid service credential");
        }
    }
}
