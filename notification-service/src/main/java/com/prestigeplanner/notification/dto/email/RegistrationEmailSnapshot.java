package com.prestigeplanner.notification.dto.email;

import java.math.BigDecimal;

public record RegistrationEmailSnapshot(String id, BigDecimal finalAmount) {
}
