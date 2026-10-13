package com.prestigeplanner.auth.unit;

import com.prestigeplanner.auth.entity.AuthSigningKey;
import com.prestigeplanner.auth.entity.LoginAudit;
import com.prestigeplanner.auth.entity.RefreshSession;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.repository.SigningKeyRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class AuthRepositoryRequiredTimestampsTest {
    @Test
    void loginAuditRecordSetsOccurrenceTimestamp() {
        LoginAuditRepository repository = mock(LoginAuditRepository.class, CALLS_REAL_METHODS);
        AtomicReference<LoginAudit> saved = captureSave(repository);

        repository.record("organizer@example.test", UUID.randomUUID(), true);

        assertThat(saved.get().getOccurredAt()).isNotNull();
        assertThat(saved.get().isSucceeded()).isTrue();
    }

    @Test
    void refreshSessionCreateSetsCreationTimestamp() {
        RefreshSessionRepository repository = mock(RefreshSessionRepository.class, CALLS_REAL_METHODS);
        AtomicReference<RefreshSession> saved = captureSave(repository);

        repository.create(
                UUID.randomUUID(), UUID.randomUUID(), "hash", Instant.now().plusSeconds(60), true);

        assertThat(saved.get().getCreatedAt()).isNotNull();
        assertThat(saved.get().isRemembered()).isTrue();
    }

    @Test
    void signingKeyInsertSetsCreationTimestamp() {
        SigningKeyRepository repository = mock(SigningKeyRepository.class, CALLS_REAL_METHODS);
        AtomicReference<AuthSigningKey> saved = captureSave(repository);

        repository.insert("key-id", "private", "public");

        assertThat(saved.get().getCreatedAt()).isNotNull();
    }

    private static <T> AtomicReference<T> captureSave(org.springframework.data.repository.CrudRepository<T, ?> repository) {
        AtomicReference<T> saved = new AtomicReference<>();
        doAnswer(invocation -> {
            saved.set(invocation.getArgument(0));
            return saved.get();
        }).when(repository).save(any());
        return saved;
    }
}
