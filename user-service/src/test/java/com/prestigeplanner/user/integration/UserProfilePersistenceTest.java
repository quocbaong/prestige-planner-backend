package com.prestigeplanner.user.integration;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.prestigeplanner.user.dto.request.*;
import com.prestigeplanner.user.dto.response.*;
import com.prestigeplanner.user.repository.UserProfileRepositoryCustomImpl;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

class UserProfilePersistenceTest {
    @Test
    void attendeeUpdatePreservesMonolithFieldsWithoutCrossDatabaseAccess() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        UUID userId = UUID.randomUUID();
        when(jdbc.queryForObject(anyString(), eq(String.class), eq(userId))).thenReturn("ATTENDEE");
        UserProfileRepositoryCustomImpl repository = new UserProfileRepositoryCustomImpl(jdbc);

        repository.update(
                userId, new UpdateProfileRequest("Test User", "0900000000", null, "Ha Noi"));

        verify(jdbc)
                .update(
                        argThat(
                                sql ->
                                        sql.contains("display_name=coalesce")
                                                && !sql.contains("address=")),
                        eq("Test User"),
                        eq("0900000000"),
                        eq(userId));
    }
}
