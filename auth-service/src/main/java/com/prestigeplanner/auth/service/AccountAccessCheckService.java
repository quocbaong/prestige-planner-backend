package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;

@Service
public class AccountAccessCheckService {
    public record Result(boolean allowed, String reason, Instant checkedAt) {}
    private final CredentialRepository credentials;
    private final RefreshSessionRepository sessions;

    public AccountAccessCheckService(CredentialRepository credentials, RefreshSessionRepository sessions) {
        this.credentials = credentials;
        this.sessions = sessions;
    }

    @Transactional(readOnly = true)
    public Result check(UUID userId) {
        var credential = credentials.byId(userId);
        String reason = credential.isEmpty() ? "ACCOUNT_NOT_FOUND"
                : !credential.get().isActive() ? "ACCOUNT_INACTIVE"
                : !sessions.hasActiveSession(userId) ? "NO_ACTIVE_SESSION" : null;
        return new Result(reason == null, reason, Instant.now());
    }
}
