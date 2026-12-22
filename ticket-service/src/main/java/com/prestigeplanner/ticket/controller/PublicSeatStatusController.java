package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.repository.TicketRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tickets/events")
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class PublicSeatStatusController {
    private final TicketRepository tickets;

    @GetMapping("/{eventId}/taken-seats")
    public Map<String, String> takenSeats(@PathVariable UUID eventId) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Object[] row : tickets.findTakenSeatStatuses(eventId)) {
            if (row == null || row.length < 2 || row[0] == null) continue;
            String seatKey = String.valueOf(row[0]);
            String status = row[1] == null ? "SOLD" : String.valueOf(row[1]);
            result.put(seatKey, "PENDING".equals(status) ? "HELD" : "SOLD");
        }
        return result;
    }
}

