package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.exception.TicketConflictException;
import com.prestigeplanner.ticket.exception.TicketWireException;
import com.prestigeplanner.ticket.qr.DynamicQrCodec;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.TicketAccessService;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/tickets")
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
public class TicketQrController {
    private final TicketRepository tickets;
    private final DynamicQrCodec codec;
    private final TicketAccessService access;
    public TicketQrController(TicketRepository tickets, DynamicQrCodec codec, TicketAccessService access) {
        this.tickets = tickets; this.codec = codec; this.access = access;
    }
    public record DynamicResponse(UUID ticketId, String payload, long ttlSeconds, @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Instant expiresAt) {
        @Override public String toString() { return "DynamicResponse[ticketId=" + ticketId + "]"; }
    }
    public record GuestResponse(UUID ticketId, String ticketCode, UUID eventId, String ticketTypeName,
            String holderName, String holderEmail, String status, @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Instant checkedInAt,
            String payload, Long ttlSeconds, @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) Instant expiresAt) {
        @Override public String toString() { return "GuestResponse[ticketId=" + ticketId + "]"; }
    }
    @GetMapping("/{ticketId}/dynamic-qr")
    @Transactional(noRollbackFor = TicketConflictException.class)
    public DynamicResponse dynamic(@PathVariable UUID ticketId, Authentication auth) {
        Ticket ticket = tickets.findByIdForUpdate(ticketId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ticket not found"));
        access.requireOwner(ticket, auth, true);
        if (ticket.getTransferredAt() != null) throw new TicketConflictException("TICKET_TRANSFERRED", "Ticket was transferred");
        if ("USED".equals(ticket.getStatus())) {
            var fields = new java.util.LinkedHashMap<String, Object>(); fields.put("checkedInAt", ticket.getCheckedInAt() == null ? null : ticket.getCheckedInAt().toString());
            throw new TicketConflictException("TICKET_ALREADY_CHECKED_IN", "Ticket already checked in", fields);
        }
        if (!"ACTIVE".equals(ticket.getStatus())) throw new TicketConflictException("TICKET_NOT_VALID", "Ticket is not valid");
        var issued = codec.issue(ticket.getId(), ticket.getTokenVersion());
        return new DynamicResponse(ticket.getId(), issued.payload(), issued.ttlSeconds(), issued.expiresAt());
    }
    @GetMapping("/guest-qr")
    public GuestResponse guest(@RequestParam(value = "t", required = false) String token) {
        int version;
        try {
            if (!token.startsWith("PPL1.")) throw new IllegalArgumentException();
            byte[] data = Base64.getUrlDecoder().decode(token.substring(5));
            if (data.length != 52) throw new IllegalArgumentException();
            version = ByteBuffer.wrap(data).getInt(16);
        } catch (RuntimeException ex) { throw invalid(); }
        var verified = codec.verifyLink(token, id -> Optional.of(version));
        if (verified.failure() != null) throw invalid();
        Ticket ticket = tickets.findById(verified.ticketId()).orElseThrow(() -> revoked());
        if (ticket.getTransferredAt() == null || ticket.getTokenVersion() != version) throw revoked();
        var issued = "ACTIVE".equals(ticket.getStatus()) ? codec.issue(ticket.getId(), version) : null;
        String name = tickets.findRowById(ticket.getId()).map(row -> row.getTicketTypeName()).orElse(null);
        return new GuestResponse(ticket.getId(), ticket.getTicketCode(), ticket.getEventId(), name,
                ticket.getHolderName(), ticket.getHolderEmail(), ticket.getStatus(), ticket.getCheckedInAt(),
                issued == null ? null : issued.payload(), issued == null ? null : issued.ttlSeconds(), issued == null ? null : issued.expiresAt());
    }
    private static TicketWireException invalid() { return new TicketWireException(HttpStatus.BAD_REQUEST, "TICKET_LINK_INVALID", "Invalid ticket link"); }
    private static TicketWireException revoked() { return new TicketWireException(HttpStatus.GONE, "TICKET_LINK_REVOKED", "Ticket link revoked"); }
}
