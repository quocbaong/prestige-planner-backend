package com.prestigeplanner.notification.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
public class UserDirectoryUnavailableException extends RuntimeException {
    public UserDirectoryUnavailableException(String target, Throwable cause) {
        super("User Service is unavailable for broadcast target: " + target, cause);
    }
}
