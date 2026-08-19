package com.prestigeplanner.user;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserProfilePersistenceTest {
    @Test
    void attendeeUpdatePreservesMonolithFieldsWithoutCrossDatabaseAccess() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UUID userId = UUID.randomUUID();
        when(jdbc.queryForObject(anyString(), eq(String.class), eq(userId))).thenReturn("ATTENDEE");
        UserRepository repository = new UserRepository(jdbc);

        repository.update(userId, new UpdateProfileRequest("Test User", "0900000000", null, "Ha Noi"));

        verify(jdbc).update(argThat(sql -> sql.contains("display_name=coalesce") && !sql.contains("address=")),
                eq("Test User"), eq("0900000000"), eq(userId));
    }
}