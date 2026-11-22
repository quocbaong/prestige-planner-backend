package com.prestigeplanner.payment.dto.response;

import java.util.List;

public record ObligationsResponse(boolean clear, List<Blocker> blockers) {
    public record Blocker(String source, String code, String message, long count) {}
}
