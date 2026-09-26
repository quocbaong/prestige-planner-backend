package com.prestigeplanner.auth.unit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.prestigeplanner.auth.config.AdminBootstrapRunner;
import com.prestigeplanner.auth.service.AuthApplicationService;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

class AdminBootstrapRunnerTest {

    private static AdminBootstrapRunner runner(
            AuthApplicationService auth, String email, String password) {
        return new AdminBootstrapRunner(auth, email, password);
    }

    @Test
    void provisionsAdminWhenConfigured() {
        AuthApplicationService auth = mock(AuthApplicationService.class);
        when(auth.provisionAdmin("admin@example.test", "S3cret-bootstrap")).thenReturn(true);

        runner(auth, "admin@example.test", "S3cret-bootstrap").run(null);

        verify(auth).provisionAdmin("admin@example.test", "S3cret-bootstrap");
    }

    @Test
    void trimsEmailBeforeProvisioning() {
        AuthApplicationService auth = mock(AuthApplicationService.class);
        when(auth.provisionAdmin("admin@example.test", "S3cret-bootstrap")).thenReturn(true);

        runner(auth, "  admin@example.test  ", "S3cret-bootstrap").run(null);

        verify(auth).provisionAdmin("admin@example.test", "S3cret-bootstrap");
    }

    @Test
    void skipsWhenEnvironmentIsNotConfigured() {
        AuthApplicationService auth = mock(AuthApplicationService.class);

        runner(auth, "", "").run(null);
        runner(auth, "admin@example.test", "").run(null);
        runner(auth, "", "S3cret-bootstrap").run(null);
        runner(auth, "   ", "S3cret-bootstrap").run(null);
        runner(auth, null, null).run(null);

        verify(auth, never()).provisionAdmin(anyString(), anyString());
    }

    @Test
    void staysQuietWhenAccountAlreadyExists() {
        AuthApplicationService auth = mock(AuthApplicationService.class);
        when(auth.provisionAdmin(anyString(), anyString())).thenReturn(false);

        assertDoesNotThrow(() -> runner(auth, "admin@example.test", "S3cret-bootstrap").run(null));

        verify(auth).provisionAdmin("admin@example.test", "S3cret-bootstrap");
    }

    @Test
    void toleratesConcurrentProvisioningFromAnotherReplica() {
        AuthApplicationService auth = mock(AuthApplicationService.class);
        when(auth.provisionAdmin(anyString(), anyString()))
                .thenThrow(new DuplicateKeyException("auth_credentials_email_key"));

        assertDoesNotThrow(() -> runner(auth, "admin@example.test", "S3cret-bootstrap").run(null));
    }
}
