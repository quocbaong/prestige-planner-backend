package com.prestigeplanner.auth.unit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AccountAccessCheckService;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.UUID;

class AccountAccessCheckServiceTest {
    @Test void checksAccountAndLiveSession() {
        var credentials = mock(CredentialRepository.class);
        var sessions = mock(RefreshSessionRepository.class);
        var service = new AccountAccessCheckService(credentials, sessions);
        UUID id = UUID.randomUUID();
        var result = service.check(id);
        assertEquals("ACCOUNT_NOT_FOUND", result.reason());
        assertFalse(result.allowed());
        assertNotNull(result.checkedAt());
        var credential = mock(Credential.class);
        when(credentials.byId(id)).thenReturn(Optional.of(credential));
        assertEquals("ACCOUNT_INACTIVE", service.check(id).reason());
        when(credential.isActive()).thenReturn(true);
        assertEquals("NO_ACTIVE_SESSION", service.check(id).reason());
        when(sessions.hasActiveSession(id)).thenReturn(true);
        result = service.check(id);
        assertTrue(result.allowed());
        assertNull(result.reason());
    }
}
