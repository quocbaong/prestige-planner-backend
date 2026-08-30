package com.prestigeplanner.order.validation;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class CanonicalTicketLines {
    private CanonicalTicketLines() {}

    public static List<TicketSelectionRequest> normalize(List<TicketSelectionRequest> input) {
        if (input == null || input.isEmpty())
            throw new IllegalArgumentException("tickets must not be empty");
        Map<UUID, Integer> merged = new HashMap<>();
        for (TicketSelectionRequest line : input) {
            if (line == null || line.getTicketTypeId() == null || line.getQuantity() <= 0)
                throw new IllegalArgumentException(
                        "Each ticket quantity must be greater than zero");
            int current = merged.getOrDefault(line.getTicketTypeId(), 0);
            if (line.getQuantity() > Integer.MAX_VALUE - current)
                throw new IllegalArgumentException("Ticket quantity is too large");
            merged.put(line.getTicketTypeId(), current + line.getQuantity());
        }
        return merged.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                .map(e -> new TicketSelectionRequest(e.getKey(), e.getValue()))
                .toList();
    }

    public static String lineString(List<TicketSelectionRequest> lines) {
        return normalize(lines).stream()
                .map(
                        l ->
                                l.getTicketTypeId().toString().toLowerCase(Locale.ROOT)
                                        + ":"
                                        + l.getQuantity())
                .reduce((a, b) -> a + "," + b)
                .orElse("");
    }

    public static String norm(String value) {
        return value == null ? "" : value.trim();
    }

    public static String orderHash(
            UUID attendeeId,
            UUID eventId,
            List<TicketSelectionRequest> lines,
            String coupon,
            String notes) {
        return sha256(
                "ord.v2|"
                        + attendeeId
                        + "|"
                        + eventId
                        + "|"
                        + lineString(lines)
                        + "|"
                        + norm(coupon)
                        + "|"
                        + norm(notes));
    }

    private static String sha256(String value) {
        try {
            byte[] d =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(64);
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash request", e);
        }
    }
}
