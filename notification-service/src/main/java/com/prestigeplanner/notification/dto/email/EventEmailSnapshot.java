package com.prestigeplanner.notification.dto.email;

import java.time.Instant;

public record EventEmailSnapshot(String title, Instant startDate, String venue, String address) {
}
