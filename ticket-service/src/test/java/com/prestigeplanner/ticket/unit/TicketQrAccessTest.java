package com.prestigeplanner.ticket.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.ticket.client.NotificationClient;
import com.prestigeplanner.ticket.controller.TicketQrController;
import com.prestigeplanner.ticket.controller.TicketTransferController;
import com.prestigeplanner.ticket.dto.request.TicketTransferRequest;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.exception.TicketConflictException;
import com.prestigeplanner.ticket.exception.TicketWireException;
import com.prestigeplanner.ticket.qr.DynamicQrCodec;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.TicketAccessService;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TicketQrAccessTest {
    private final UUID owner = UUID.randomUUID(), id = UUID.randomUUID(), event = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-24T10:00:00Z");
    private TicketRepository repository;
    private Ticket ticket;
    private TicketAccessService access;
    private final TransactionOperations transactions = spy(TransactionOperations.withoutTransaction());
    private TicketQrController qr;
    private TicketTransferController transfers;
    private DynamicQrCodec codec;
    private MockRestServiceServer server;
    private NotificationClient notifications;
    private JwtAuthenticationToken auth(UUID user, String email) {
        return new JwtAuthenticationToken(Jwt.withTokenValue("test").header("alg", "none")
            .subject(email).claim("userId", user.toString()).claim("fullName", "Owner").build());
    }
    @BeforeEach void setup() {
        repository = mock(TicketRepository.class); notifications = mock(NotificationClient.class);
        ticket = Ticket.builder().id(id).eventId(event).ticketCode("ticket").ownerId(owner)
                .holderEmail("owner@example.com").status("ACTIVE").build();
        when(repository.findByIdForUpdate(id)).thenReturn(Optional.of(ticket));
        when(repository.findById(id)).thenReturn(Optional.of(ticket));
        when(repository.findByTicketCodeForUpdate("ticket")).thenReturn(Optional.of(ticket));
        when(repository.findByTicketCode("ticket")).thenReturn(Optional.of(ticket));
        when(repository.save(any(Ticket.class))).thenAnswer(x -> x.getArgument(0));
        var builder = RestClient.builder(); server = MockRestServiceServer.bindTo(builder).build();
        access = new TicketAccessService(repository, builder.build(), "internal", Duration.ofHours(1),
                Clock.fixed(now, ZoneOffset.UTC), transactions);
        codec = new DynamicQrCodec("01234567890123456789012345678901", 60, 10, Clock.fixed(now, ZoneOffset.UTC));
        qr = new TicketQrController(repository, codec, access);
        transfers = new TicketTransferController(repository, notifications, access, codec);
        ReflectionTestUtils.setField(transfers, "frontendUrl", "https://example.test");
    }
    private void eventStarts(String date) {
        server.expect(requestTo("/api/v1/internal/events/" + event + "/ownership"))
            .andRespond(withSuccess("{\"startDate\":\"" + date + "\"}", MediaType.APPLICATION_JSON));
    }
    private TicketTransferRequest transferRequest() {
        return new TicketTransferRequest("guest@example.com", "Guest", "Owner", "Event", "Venue", "", "", "");
    }
    @Test void ownedQrReadsNeverLockOrSave() throws Exception {
        var response = qr.dynamic(id, auth(owner, "owner@example.com"));
        assertTrue(response.payload().startsWith("PPQ1."));
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(response);
        assertFalse(json.contains("secret")); assertFalse(json.contains("key"));
        var other = auth(UUID.randomUUID(), "other@example.com");
        assertThrows(AccessDeniedException.class, () -> qr.dynamic(id, other));
        verify(repository, times(2)).findById(id);
        verify(transactions, never()).execute(any());
        verify(repository, never()).findByIdForUpdate(any());
        verify(repository, never()).save(any());
    }
    @Test void nonOwnerCannotTransferOrRevoke() {
        var other = auth(UUID.randomUUID(), "other@example.com");
        assertThrows(AccessDeniedException.class, () -> transfers.transfer("ticket", transferRequest(), other));
        assertThrows(AccessDeniedException.class, () -> transfers.revoke("ticket", null, other));
    }
    @Test void ineligibleLegacyClaimsNeverLockOrSave() {
        ticket.setOwnerId(null);
        assertThrows(AccessDeniedException.class, () -> qr.dynamic(id, auth(owner, "other@example.com")));
        ticket.setTransferredAt(now);
        assertThrows(AccessDeniedException.class, () -> qr.dynamic(id, auth(owner, "owner@example.com")));
        verify(repository, times(2)).findById(id);
        verify(transactions, never()).execute(any());
        verify(repository, never()).findByIdForUpdate(any());
        verify(repository, never()).save(any());
    }
    @Test void matchingLegacyEmailClaimsUnderLock() {
        var entityManager = mock(EntityManager.class);
        ReflectionTestUtils.setField(access, "entityManager", entityManager);
        ticket.setOwnerId(null);
        qr.dynamic(id, auth(owner, "OWNER@example.com"));
        assertEquals(owner, ticket.getOwnerId());
        verify(transactions, times(1)).execute(any());
        var order = inOrder(repository, transactions, entityManager);
        order.verify(repository).findById(id);
        order.verify(transactions).execute(any());
        order.verify(entityManager).detach(ticket);
        order.verify(repository).findByIdForUpdate(id);
        order.verify(repository).save(ticket);
    }
    @Test void legacyClaimWorksWithoutJpaContainer() {
        ticket.setOwnerId(null);
        var standalone = new TicketAccessService(repository, RestClient.create(), "internal",
                Duration.ofHours(1), Clock.fixed(now, ZoneOffset.UTC));
        assertSame(ticket, standalone.resolveOwnedTicket(ticket, auth(owner, "owner@example.com")));
        assertEquals(owner, ticket.getOwnerId());
        verify(repository).findByIdForUpdate(id);
        verify(repository).save(ticket);
    }
    @Test void concurrentLegacyClaimUsesLockedOwnerAndStatusWithoutSavingAgain() {
        ticket.setOwnerId(null);
        var locked = Ticket.builder().id(id).ownerId(owner).status("USED").checkedInAt(now).build();
        when(repository.findByIdForUpdate(id)).thenReturn(Optional.of(locked));
        var caller = auth(owner, "owner@example.com");
        assertEquals("TICKET_ALREADY_CHECKED_IN",
                assertThrows(TicketConflictException.class, () -> qr.dynamic(id, caller)).getCode());
        locked.setOwnerId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> qr.dynamic(id, caller));
        verify(repository, never()).save(any());
    }
    @Test void missingGuestTokenIsInvalid() {
        var error = assertThrows(TicketWireException.class, () -> qr.guest(null));
        assertEquals(400, error.getStatusCode().value());
        assertEquals("TICKET_LINK_INVALID", error.getCode());
        verifyNoInteractions(repository);
    }
    @Test void transferAndRevokeInvalidateLinkAndQr() {
        eventStarts("2026-11-24T12:00:00Z"); eventStarts("2026-11-24T12:00:00Z");
        transfers.transfer("ticket", transferRequest(), auth(owner, "owner@example.com"));
        var args = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(notifications).sendEvent(eq("ticket.transferred"), args.capture());
        String url = (String) args.getValue().get("dynamicQrUrl");
        assertTrue(url.startsWith("https://example.test/tickets/guest-view?t=PPL1."));
        assertFalse(url.contains("code=")); assertFalse(url.contains("email="));
        String link = url.substring(url.indexOf("?t=") + 3);
        assertEquals("TICKET_TRANSFERRED", assertThrows(TicketConflictException.class, () -> qr.dynamic(id, auth(owner, "owner@example.com"))).getCode());
        String oldQr = qr.guest(link).payload(); assertNotNull(oldQr);
        transfers.revoke("ticket", null, auth(owner, "owner@example.com"));
        assertEquals("TICKET_LINK_REVOKED", assertThrows(TicketWireException.class, () -> qr.guest(link)).getCode());
        assertNotNull(codec.verify(oldQr, key -> Optional.of(ticket.getTokenVersion())).failure());
        assertFalse(transfers.getGuestStatus("ticket", null).containsKey("holderEmail"));
        assertFalse(transfers.getGuestStatus("ticket", null).containsKey("holderName"));
        server.verify();
    }
    @Test void transferUsesProbeTitleAndOnlineFlag() {
        server.expect(requestTo("/api/v1/internal/events/" + event + "/ownership"))
            .andRespond(withSuccess("{\"startDate\":\"2026-11-24T12:00:00Z\",\"title\":\"Real Event\",\"isOnline\":false}", MediaType.APPLICATION_JSON));
        var request = new TicketTransferRequest("guest@example.com", "Guest", "Owner", null, "Online venue", "", "", "");
        transfers.transfer("ticket", request, auth(owner, "owner@example.com"));
        var payload = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(notifications).sendEvent(eq("ticket.transferred"), payload.capture());
        assertEquals("Real Event", payload.getValue().get("eventTitle"));
        assertEquals(false, payload.getValue().get("isOnline"));
        assertEquals(ticket.getTokenVersion(), payload.getValue().get("tokenVersion"));
        server.verify();
    }
    @Test void revokeUsesProbeTitleWithEmptyBody() {
        ticket.setHolderEmail("guest@example.com");
        server.expect(requestTo("/api/v1/internal/events/" + event + "/ownership"))
            .andRespond(withSuccess("{\"startDate\":\"2026-11-24T12:00:00Z\",\"title\":\"Real Event\"}", MediaType.APPLICATION_JSON));
        transfers.revoke("ticket", Map.of(), auth(owner, "owner@example.com"));
        var payload = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(notifications).sendEvent(eq("ticket.revoked"), payload.capture());
        assertEquals("Real Event", payload.getValue().get("eventTitle"));
        assertEquals(ticket.getTokenVersion(), payload.getValue().get("tokenVersion"));
        server.verify();
    }
    @Test void checkedInAndGuestStatusWireShapes() throws Exception {
        ticket.setStatus("USED"); ticket.setCheckedInAt(now);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(qr, transfers)
                .setControllerAdvice(new com.prestigeplanner.ticket.exception.TicketExceptionHandler()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/tickets/{id}/dynamic-qr", id)
                .principal(auth(owner, "owner@example.com")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("TICKET_ALREADY_CHECKED_IN"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.checkedInAt").value(now.toString()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/tickets/ticket/guest-status"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.holderEmail").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.holderName").doesNotExist());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/tickets/guest-qr"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("TICKET_LINK_INVALID"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/tickets/guest-qr").param("t", "invalid"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("TICKET_LINK_INVALID"));
    }
    @Test void transferLockBoundary() {
        eventStarts("2026-11-24T11:01:00Z");
        eventStarts("2026-11-24T11:00:00Z");
        transfers.transfer("ticket", transferRequest(), auth(owner, "owner@example.com"));
        int version = ticket.getTokenVersion();
        var ex = assertThrows(TicketConflictException.class, () -> transfers.revoke("ticket", null, auth(owner, "owner@example.com")));
        assertEquals("TRANSFER_LOCKED", ex.getCode()); assertEquals(now.toString(), ex.getFields().get("lockedFrom"));
        assertEquals(version, ticket.getTokenVersion()); assertNotNull(ticket.getTransferredAt());
    }
}
