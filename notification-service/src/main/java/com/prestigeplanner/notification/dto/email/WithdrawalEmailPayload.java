package com.prestigeplanner.notification.dto.email;

public record WithdrawalEmailPayload(
        OrganizerEmailSnapshot organizer,
        WithdrawalRequestEmailSnapshot request,
        String status) {
}
