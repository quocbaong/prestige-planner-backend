package com.prestigeplanner.notification.dto.email;

import java.util.List;

public record TicketConfirmationEmailPayload(
        AttendeeEmailSnapshot attendee,
        OrganizerEmailSnapshot organizer,
        EventEmailSnapshot event,
        RegistrationEmailSnapshot registration,
        List<TicketEmailItem> tickets) {
}
