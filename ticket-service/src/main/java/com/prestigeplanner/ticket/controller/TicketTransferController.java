package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.client.NotificationClient;
import com.prestigeplanner.ticket.dto.request.TicketTransferRequest;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.repository.TicketRowProjection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/tickets")
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketTransferController {

    private final TicketRepository store;
    private final NotificationClient notifications;

    @Value("${prestigeplanner.ticket.frontend-url:http://localhost:5173}")
    private String frontendUrl;

    @PostMapping("/{ticketCode}/transfer")
    public TicketItemResponse transfer(
            @PathVariable String ticketCode,
            @RequestBody TicketTransferRequest request
    ) {
        if (request == null || request.recipientEmail() == null || request.recipientEmail().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email người nhận vé là bắt buộc");
        }

        Ticket ticket = findTicket(ticketCode);
        if (!"ACTIVE".equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vé không ở trạng thái hợp lệ để chuyển nhượng (đã qua cổng hoặc đã hủy)");
        }

        String recipientEmail = request.recipientEmail().trim();
        String recipientName = request.recipientName() != null ? request.recipientName().trim() : "";
        ticket.setHolderEmail(recipientEmail);
        ticket.setHolderName(recipientName);
        ticket.setUpdatedAt(Instant.now());
        final Ticket saved = store.save(ticket);

        String baseFront = (frontendUrl == null ? "http://localhost:5173" : frontendUrl).replaceAll("/+$", "");
        String eventTitle = request.eventTitle() != null ? request.eventTitle() : "Sự kiện";
        String venue = request.venue() != null ? request.venue() : "";
        String seatNumber = request.seatNumber() != null ? request.seatNumber() : "";

        String dynamicQrUrl = baseFront + "/tickets/guest-view"
                + "?code=" + urlEncode(saved.getTicketCode())
                + "&email=" + urlEncode(recipientEmail)
                + "&name=" + urlEncode(recipientName)
                + "&event=" + urlEncode(eventTitle)
                + "&venue=" + urlEncode(venue)
                + (seatNumber.isBlank() ? "" : "&seat=" + urlEncode(seatNumber));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticketCode", saved.getTicketCode());
        payload.put("recipientEmail", recipientEmail);
        payload.put("recipientName", recipientName);
        payload.put("senderName", request.senderName() != null && !request.senderName().isBlank() ? request.senderName() : "Một người bạn");
        payload.put("eventTitle", eventTitle);
        payload.put("venue", venue);
        payload.put("address", request.address());
        payload.put("startDate", request.startDate());
        payload.put("seatNumber", seatNumber);
        payload.put("dynamicQrUrl", dynamicQrUrl);

        notifications.sendEvent("ticket.transferred", payload);

        return store.findRowById(saved.getId()).map(this::item).orElseGet(() -> toResponse(saved));
    }

    @PostMapping("/{ticketCode}/revoke-transfer")
    public TicketItemResponse revoke(@PathVariable String ticketCode) {
        Ticket ticket = findTicket(ticketCode);
        if (!"ACTIVE".equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể thu hồi vé đã qua cổng hoặc đã hủy");
        }

        ticket.setHolderEmail(null);
        ticket.setHolderName(null);
        ticket.setUpdatedAt(Instant.now());
        final Ticket saved = store.save(ticket);

        return store.findRowById(saved.getId()).map(this::item).orElseGet(() -> toResponse(saved));
    }

    private Ticket findTicket(String ticketCode) {
        return store.findByTicketCode(ticketCode)
                .or(() -> {
                    try {
                        return store.findById(UUID.fromString(ticketCode));
                    } catch (Exception ignored) {
                        return java.util.Optional.empty();
                    }
                })
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy vé: " + ticketCode));
    }

    private TicketItemResponse item(TicketRowProjection row) {
        return new TicketItemResponse(
                row.getId(),
                row.getTicketCode(),
                row.getTicketTypeName(),
                row.getTicketPrice(),
                row.getStatus(),
                row.getQrToken(),
                row.getQrImageUrl(),
                row.getCheckedInAt(),
                row.getHolderName(),
                row.getHolderEmail()
        );
    }

    private TicketItemResponse toResponse(Ticket ticket) {
        return TicketItemResponse.builder()
                .id(ticket.getId())
                .ticketCode(ticket.getTicketCode())
                .status(ticket.getStatus())
                .checkedInAt(ticket.getCheckedInAt())
                .holderName(ticket.getHolderName())
                .holderEmail(ticket.getHolderEmail())
                .build();
    }

    private static String urlEncode(String val) {
        if (val == null) return "";
        try {
            return URLEncoder.encode(val, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return val;
        }
    }
}
