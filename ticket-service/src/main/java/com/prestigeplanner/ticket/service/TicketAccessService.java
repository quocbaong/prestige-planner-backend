package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.config.Identity;
import com.prestigeplanner.ticket.dto.response.EventOwnershipResponse;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.exception.TicketConflictException;
import com.prestigeplanner.ticket.repository.TicketRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
public class TicketAccessService {
    @PersistenceContext
    private EntityManager entityManager;
    private final TicketRepository tickets;
    private final RestClient event;
    private final String token;
    private final Duration lockBefore;
    private final Clock clock;
    private final TransactionOperations transactions;

    @Autowired
    public TicketAccessService(TicketRepository tickets,
            @Value("${prestigeplanner.ticket.event-service-url:http://localhost:8083}") String eventUrl,
            @Value("${prestigeplanner.ticket.event-compatibility-token:local-event-token}") String token,
            @Value("${prestigeplanner.ticket.transfer.lock-before:60m}") Duration lockBefore,
            TransactionOperations transactions) {
        this(tickets, RestClient.create(eventUrl), token, lockBefore, Clock.systemUTC(), transactions);
    }
    public TicketAccessService(TicketRepository tickets, RestClient event, String token, Duration lockBefore, Clock clock) {
        this(tickets, event, token, lockBefore, clock, TransactionOperations.withoutTransaction());
    }
    public TicketAccessService(TicketRepository tickets, RestClient event, String token, Duration lockBefore,
            Clock clock, TransactionOperations transactions) {
        this.tickets = tickets; this.event = event; this.token = token; this.lockBefore = lockBefore; this.clock = clock;
        this.transactions = transactions;
    }
    public void requireOwner(Ticket ticket, Authentication auth, boolean claim) {
        var user = Identity.user(auth);
        if (user.equals(ticket.getOwnerId())) return;
        String email = ((Jwt) auth.getPrincipal()).getSubject();
        if (ticket.getOwnerId() == null && ticket.getTransferredAt() == null && email != null
                && ticket.getHolderEmail() != null && ticket.getHolderEmail().equalsIgnoreCase(email)) {
            if (claim) { ticket.setOwnerId(user); tickets.save(ticket); }
            return;
        }
        throw new AccessDeniedException("Ticket access denied");
    }
    public Ticket resolveOwnedTicket(Ticket snapshot, Authentication auth) {
        requireOwner(snapshot, auth, false);
        if (snapshot.getOwnerId() != null) return snapshot;

        return java.util.Objects.requireNonNull(transactions.execute(status -> {
            // Discard any snapshot retained by Open EntityManager in View before locking.
            if (entityManager != null) entityManager.detach(snapshot);
            Ticket locked = tickets.findByIdForUpdate(snapshot.getId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ticket not found"));
            requireOwner(locked, auth, true);
            return locked;
        }));
    }
    public EventOwnershipResponse requireUnlocked(Ticket ticket) {
        EventOwnershipResponse result;
        try {
            result = event.get().uri("/api/v1/internal/events/{id}/ownership", ticket.getEventId())
                    .header("X-Service-Token", token).retrieve().body(EventOwnershipResponse.class);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Event ownership unavailable");
        }
        if (result == null || result.getStartDate() == null)
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Event start unavailable");
        Instant lockedFrom = result.getStartDate().minus(lockBefore);
        if (!clock.instant().isBefore(lockedFrom))
            throw new TicketConflictException("TRANSFER_LOCKED", "Transfer is locked", Map.of("lockedFrom", lockedFrom.toString()));
        return result;
    }
    public Instant now() { return clock.instant(); }
    public static String subject(Authentication auth) { return ((Jwt) auth.getPrincipal()).getSubject(); }
    public static String fullName(Authentication auth) { return ((Jwt) auth.getPrincipal()).getClaimAsString("fullName"); }
}
