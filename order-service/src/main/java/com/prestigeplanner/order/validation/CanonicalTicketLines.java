package com.prestigeplanner.order.validation;

import com.prestigeplanner.order.dto.request.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class CanonicalTicketLines {
    private CanonicalTicketLines() {}

    public static List<TicketSelectionRequest> normalize(List<TicketSelectionRequest> input) {
        if (input == null || input.isEmpty())
            throw new IllegalArgumentException("tickets must not be empty");
        Map<UUID, Integer> mergedQty = new HashMap<>();
        Map<UUID, List<String>> mergedSeats = new HashMap<>();
        Map<UUID, Map<String, String>> mergedLabels = new HashMap<>();
        Set<String> allSeats = new HashSet<>();

        for (TicketSelectionRequest line : input) {
            if (line == null || line.getTicketTypeId() == null || line.getQuantity() <= 0)
                throw new IllegalArgumentException(
                        "Each ticket quantity must be greater than zero");
            UUID typeId = line.getTicketTypeId();
            int current = mergedQty.getOrDefault(typeId, 0);
            if (line.getQuantity() > Integer.MAX_VALUE - current)
                throw new IllegalArgumentException("Ticket quantity is too large");
            mergedQty.put(typeId, current + line.getQuantity());

            List<String> seats = line.getSeatKeys();
            if (seats != null && !seats.isEmpty()) {
                if (seats.size() != line.getQuantity()) {
                    throw new IllegalArgumentException("seatKeys count must match ticket quantity");
                }
                List<String> targetSeats = mergedSeats.computeIfAbsent(typeId, k -> new ArrayList<>());
                Map<String, String> targetLabels = mergedLabels.computeIfAbsent(typeId, k -> new LinkedHashMap<>());
                for (String rawKey : seats) {
                    String key = rawKey == null ? "" : rawKey.trim();
                    if (key.isEmpty()) {
                        throw new IllegalArgumentException("Seat key must not be blank");
                    }
                    if (!allSeats.add(key)) {
                        throw new IllegalArgumentException("Duplicate seat selected: " + key);
                    }
                    targetSeats.add(key);
                    if (line.getSeatLabels() != null && line.getSeatLabels().get(key) != null) {
                        targetLabels.put(key, line.getSeatLabels().get(key));
                    }
                }
            }
        }
        return mergedQty.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(UUID::toString)))
                .map(e -> {
                    UUID typeId = e.getKey();
                    int qty = e.getValue();
                    List<String> seats = mergedSeats.get(typeId);
                    if (seats == null || seats.isEmpty()) {
                        return new TicketSelectionRequest(typeId, qty);
                    }
                    if (seats.size() != qty) {
                        throw new IllegalArgumentException(
                                "Cannot mix seated and unseated quantities for the same ticket type");
                    }
                    List<String> sorted = seats.stream().sorted().toList();
                    Map<String, String> labels = mergedLabels.getOrDefault(typeId, Map.of());
                    return new TicketSelectionRequest(typeId, qty, sorted, labels.isEmpty() ? null : labels);
                })
                .toList();
    }

    public static String lineString(List<TicketSelectionRequest> lines) {
        return normalize(lines).stream()
                .map(l -> {
                    String base = l.getTicketTypeId().toString().toLowerCase(Locale.ROOT)
                            + ":"
                            + l.getQuantity();
                    if (l.getSeatKeys() == null || l.getSeatKeys().isEmpty()) {
                        return base;
                    }
                    return base + "[" + String.join("|", l.getSeatKeys()) + "]";
                })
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
