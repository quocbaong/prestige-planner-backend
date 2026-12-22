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
    private final com.prestigeplanner.ticket.service.TicketAccessService access;
    private final com.prestigeplanner.ticket.qr.DynamicQrCodec codec;

    @Value("${prestigeplanner.ticket.frontend-url:http://localhost:5173}")
    private String frontendUrl;

    @org.springframework.transaction.annotation.Transactional
    @PostMapping("/{ticketCode}/transfer")
    public TicketItemResponse transfer(
            @PathVariable String ticketCode,
            @RequestBody TicketTransferRequest request,
            org.springframework.security.core.Authentication auth
    ) {
        if (request == null || request.recipientEmail() == null || request.recipientEmail().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email người nhận vé là bắt buộc");
        }

        Ticket ticket = findTicketForUpdate(ticketCode);
        access.requireOwner(ticket, auth, false);
        var event = access.requireUnlocked(ticket);
        if (!"ACTIVE".equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vé không ở trạng thái hợp lệ để chuyển nhượng (đã qua cổng hoặc đã hủy)");
        }

        access.requireOwner(ticket, auth, true);
        String recipientEmail = request.recipientEmail().trim();
        String recipientName = request.recipientName() != null ? request.recipientName().trim() : "";
        ticket.setTransferredAt(access.now());
        ticket.setTokenVersion(ticket.getTokenVersion() + 1);
        ticket.setHolderEmail(recipientEmail);
        ticket.setHolderName(recipientName);
        ticket.setUpdatedAt(Instant.now());
        final Ticket saved = store.save(ticket);

        String baseFront = (frontendUrl == null ? "http://localhost:5173" : frontendUrl).replaceAll("/+$", "");
        String eventTitle = eventTitle(event.getTitle(), request.eventTitle());
        String venue = request.venue() != null ? request.venue() : "";
        String seatNumber = saved.getSeatLabel() != null && !saved.getSeatLabel().isBlank()
                ? saved.getSeatLabel()
                : (request.seatNumber() != null ? request.seatNumber() : "");

        String effectiveEventId = request.eventId() != null && !request.eventId().isBlank()
                ? request.eventId()
                : (saved.getEventId() != null ? saved.getEventId().toString() : "");

        boolean isOnline = event.getIsOnline() != null ? event.getIsOnline() : Boolean.TRUE.equals(request.isOnline())
                || (venue != null && (venue.toLowerCase().contains("online") || venue.toLowerCase().contains("trực tuyến") || venue.toLowerCase().contains("meet") || venue.toLowerCase().contains("zoom") || venue.toLowerCase().contains("teams")))
                || (eventTitle != null && (eventTitle.toLowerCase().contains("online") || eventTitle.toLowerCase().contains("trực tuyến")));

        String dynamicQrUrl = baseFront + "/tickets/guest-view?t=" + urlEncode(codec.issueLink(saved.getId(), saved.getTokenVersion()));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticketCode", saved.getTicketCode());
        payload.put("tokenVersion", saved.getTokenVersion());
        payload.put("recipientEmail", recipientEmail);
        payload.put("recipientName", recipientName);
        payload.put("senderName", request.senderName() != null && !request.senderName().isBlank() ? request.senderName() : "Một người bạn");
        payload.put("eventTitle", eventTitle);
        payload.put("venue", venue);
        payload.put("address", request.address());
        payload.put("startDate", request.startDate());
        payload.put("seatNumber", seatNumber);
        payload.put("dynamicQrUrl", dynamicQrUrl);
        payload.put("isOnline", isOnline);
        payload.put("eventId", effectiveEventId);

        notifications.sendEvent("ticket.transferred", payload);

        return store.findRowById(saved.getId()).map(this::item).orElseGet(() -> toResponse(saved));
    }

    @org.springframework.transaction.annotation.Transactional
    @PostMapping("/{ticketCode}/revoke-transfer")
    public TicketItemResponse revoke(
            @PathVariable String ticketCode,
            @RequestBody(required = false) Map<String, Object> body,
            org.springframework.security.core.Authentication auth
    ) {
        Ticket ticket = findTicketForUpdate(ticketCode);
        access.requireOwner(ticket, auth, false);
        var event = access.requireUnlocked(ticket);
        if (!"ACTIVE".equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Không thể thu hồi vé đã qua cổng hoặc đã hủy");
        }

        access.requireOwner(ticket, auth, true);
        String previousHolderEmail = ticket.getHolderEmail();
        String previousHolderName = ticket.getHolderName();

        ticket.setTokenVersion(ticket.getTokenVersion() + 1);
        ticket.setTransferredAt(null);
        ticket.setHolderEmail(access.subject(auth));
        ticket.setHolderName(access.fullName(auth));
        ticket.setUpdatedAt(Instant.now());
        final Ticket saved = store.save(ticket);

        if (previousHolderEmail != null && !previousHolderEmail.isBlank()) {
            String eventTitle = eventTitle(event.getTitle(), body != null && body.get("eventTitle") != null
                    ? String.valueOf(body.get("eventTitle")) : null);
            String senderName = body != null && body.get("senderName") != null
                    ? String.valueOf(body.get("senderName"))
                    : "Chủ sở hữu vé";

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ticketCode", saved.getTicketCode());
            payload.put("tokenVersion", saved.getTokenVersion());
            payload.put("recipientEmail", previousHolderEmail);
            payload.put("recipientName", previousHolderName != null ? previousHolderName : "");
            payload.put("senderName", senderName);
            payload.put("eventTitle", eventTitle);
            payload.put("reason", "Chủ sở hữu đã thu hồi vé về tài khoản chính.");

            notifications.sendEvent("ticket.revoked", payload);
        }

        return store.findRowById(saved.getId()).map(this::item).orElseGet(() -> toResponse(saved));
    }

    @GetMapping("/{ticketCode}/guest-status")
    public Map<String, Object> getGuestStatus(
            @PathVariable String ticketCode,
            @RequestParam(required = false) String email
    ) {
        Ticket ticket = findTicket(ticketCode);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ticketCode", ticket.getTicketCode());
        res.put("status", ticket.getStatus());

        if (!"ACTIVE".equals(ticket.getStatus())) {
            res.put("valid", false);
            res.put("reason", "TICKET_INACTIVE");
            res.put("message", "Vé này không còn khả dụng (đã check-in hoặc đã hủy).");
            return res;
        }

        String currentHolder = ticket.getHolderEmail();
        if (currentHolder == null || currentHolder.isBlank()) {
            res.put("valid", false);
            res.put("reason", "TICKET_REVOKED");
            res.put("message", "Vé này đã được chủ sở hữu thu hồi về tài khoản chính. Liên kết và mã QR không còn tồn tại.");
            return res;
        }

        if (email != null && !email.isBlank() && !currentHolder.equalsIgnoreCase(email.trim())) {
            res.put("valid", false);
            res.put("reason", "EMAIL_MISMATCH");
            res.put("message", "Email truy cập không khớp với người nhận vé.");
            return res;
        }

        res.put("valid", true);
        res.put("message", "Vé hợp lệ.");
        return res;
    }

    private Ticket findTicketForUpdate(String ticketCode) {
        return store.findByTicketCodeForUpdate(ticketCode).or(() -> {
            try { return store.findByIdForUpdate(UUID.fromString(ticketCode)); }
            catch (IllegalArgumentException ignored) { return java.util.Optional.empty(); }
        }).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ticket not found"));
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
                row.getHolderEmail(),
                row.getSeatKey(),
                row.getSeatLabel()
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
                .seatKey(ticket.getSeatKey())
                .seatLabel(ticket.getSeatLabel())
                .build();
    }

    private static String eventTitle(String probeTitle, String requestTitle) {
        if (probeTitle != null && !probeTitle.isBlank()) return probeTitle;
        if (requestTitle != null && !requestTitle.isBlank()) return requestTitle;
        return "Sự kiện";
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
