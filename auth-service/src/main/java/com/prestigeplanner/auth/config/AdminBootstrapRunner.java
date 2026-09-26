package com.prestigeplanner.auth.config;

import com.prestigeplanner.auth.service.AuthApplicationService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * Provisions the first ADMIN account at deploy time.
 *
 * <p>Public registration cannot mint an ADMIN ({@code AuthApplicationService.ALLOWED_ROLES}), so
 * without this runner a fresh deployment would have no path at all to /api/v1/admin/**. The
 * credentials are read from the environment; when they are absent the runner is a no-op, which is
 * what local development and CI want.
 *
 * <p>The runner is idempotent: provisioning reports false when the account already exists, so it
 * is safe to leave the variables set across restarts. Rotate the password through the normal
 * password-change flow and then unset ADMIN_BOOTSTRAP_PASSWORD.
 *
 * <p>Note: this deliberately does NOT use {@code @ConditionalOnProperty}. Because the properties
 * are declared as {@code ${ADMIN_BOOTSTRAP_EMAIL:}}, an unset variable resolves to the empty
 * string, which @ConditionalOnProperty reads as "present" -- the bean would activate even when
 * unconfigured. The blank check in {@link #run} is the real guard.
 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private final AuthApplicationService auth;
    private final String adminEmail;
    private final String adminPassword;

    public AdminBootstrapRunner(
            AuthApplicationService auth,
            @Value("${prestigeplanner.auth.bootstrap.admin-email:}") String adminEmail,
            @Value("${prestigeplanner.auth.bootstrap.admin-password:}") String adminPassword) {
        this.auth = auth;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (adminEmail == null
                || adminEmail.isBlank()
                || adminPassword == null
                || adminPassword.isBlank()) {
            log.info(
                    "Admin bootstrap skipped: ADMIN_BOOTSTRAP_EMAIL and ADMIN_BOOTSTRAP_PASSWORD"
                            + " are not both set");
            return;
        }

        String email = adminEmail.trim();
        try {
            if (!auth.provisionAdmin(email, adminPassword)) {
                log.info("Admin bootstrap skipped: an account for {} already exists", email);
                return;
            }
            log.warn(
                    "Bootstrap ADMIN {} created. Change this password now, then remove"
                            + " ADMIN_BOOTSTRAP_PASSWORD from the deployment environment.",
                    email);
        } catch (DuplicateKeyException concurrentInsert) {
            // Two replicas booting at once: the other one won, which is the desired end state.
            log.info("Admin bootstrap skipped: {} was created concurrently by another instance", email);
        }
    }
}
