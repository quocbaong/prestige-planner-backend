package com.prestigeplanner.user.integration;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.dto.request.*;
import com.prestigeplanner.user.dto.response.*;
import com.prestigeplanner.user.kafka.consumer.UserRegisteredConsumer;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.VendorProfileRepository;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;

import org.junit.jupiter.api.Test;

class UserServiceContextTest {
    @Test
    void duplicateUserRegisteredCreatesProfileOnlyOnce() throws Exception {
        UserInboxRepository inbox = mock(UserInboxRepository.class);
        UserProfileRepository users = mock(UserProfileRepository.class);
        OrganizerProfileRepository organizers = mock(OrganizerProfileRepository.class);
        AttendeeProfileRepository attendees = mock(AttendeeProfileRepository.class);
        when(inbox.begin(any(), eq("UserRegistered"), eq("user-registration-correlation")))
                .thenReturn(true, false);
        var consumer =
                new UserRegisteredConsumer(inbox, users, organizers, attendees, mock(VendorProfileRepository.class), mock(UpgradeRequestRepository.class), new ObjectMapper());
        String event =
                """
{"eventId":"11111111-1111-1111-1111-111111111111","eventType":"UserRegistered","correlationId":"user-registration-correlation","payload":{"userId":"22222222-2222-2222-2222-222222222222","email":"a@b.com","role":"ATTENDEE","fullName":"A","companyName":"","isVerified":false}}
""";
        consumer.consume(event);
        consumer.consume(event);
        verify(users, times(1)).create(any(), eq("a@b.com"), eq("ATTENDEE"), eq(false));
        verify(attendees, times(1)).create(any(), eq("A"));
        verify(inbox, times(2)).begin(any(), eq("UserRegistered"), eq("user-registration-correlation"));
    }
}
