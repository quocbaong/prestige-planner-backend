package com.prestigeplanner.user.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
import com.prestigeplanner.user.repository.UserProfileRepository;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class UserRegisteredConsumerTest {
    @Test
    void ignoresNotificationCommandWithoutReadingUserPayload() throws Exception {
        UserInboxRepository inbox = mock(UserInboxRepository.class);
        UserProfileRepository users = mock(UserProfileRepository.class);
        OrganizerProfileRepository organizers = mock(OrganizerProfileRepository.class);
        AttendeeProfileRepository attendees = mock(AttendeeProfileRepository.class);
        var consumer = new UserRegisteredConsumer(inbox, users, organizers, attendees, new ObjectMapper());

        consumer.consume("""
                {"eventId":"00000000-0000-0000-0000-000000000001",
                 "eventType":"auth.otp.requested",
                 "payload":{"email":"user@example.test","otp":"123456"}}
                """);

        verifyNoInteractions(inbox, users, organizers, attendees);
    }
}
