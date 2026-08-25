package com.prestigeplanner.ticket.validation;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class CanonicalTicketLines {
    private CanonicalTicketLines() {}

    public static List<TicketLineRequest> normalize(List<TicketLineRequest> input) {
        if (input == null || input.isEmpty())
            throw new IllegalArgumentException("tickets must not be empty");
        Map<UUID, Integer> merged = new HashMap<>();
        for (TicketLineRequest line : input) {
            if (line == null
                    || line.getTicketTypeId() == null
                    || line.getQuantity() == null
                    || line.getQuantity() <= 0)
                throw new IllegalArgumentException(
                        "Each ticket quantity must be greater than zero");
            int current = merged.getOrDefault(line.getTicketTypeId(), 0);
            if (line.getQuantity() > Integer.MAX_VALUE - current)
                throw new IllegalArgumentException("Ticket quantity is too large");
            merged.put(line.getTicketTypeId(), current + line.getQuantity());
        }
        return merged.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                .map(e -> new TicketLineRequest(e.getKey(), e.getValue()))
                .toList();
    }

    public static String lineString(List<TicketLineRequest> lines) {
        return normalize(lines).stream()
                .map(
                        l ->
                                l.getTicketTypeId().toString().toLowerCase(Locale.ROOT)
                                        + ":"
                                        + l.getQuantity())
                .reduce((a, b) -> a + "," + b)
                .orElse("");
    }

    public static String issuanceHash(
            UUID registrationId, UUID eventId, List<TicketLineRequest> lines) {
        return sha256("tkt.v1|" + registrationId + "|" + eventId + "|" + lineString(lines));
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
            throw new IllegalStateException("Unable to hash issuance request", e);
        }
    }
}
