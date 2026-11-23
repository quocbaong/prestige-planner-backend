package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.client.NotificationClient;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.MarketplaceSettingRepository;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingAcceptanceService;
import com.prestigeplanner.marketplace.service.MarketplaceSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class BookingAcceptanceTest {
    static String eventId(String type) {
        String id = UUID.nameUUIDFromBytes((type + ":B1").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        assertEquals(id, UUID.fromString(id).toString());
        return id;
    }
    final ServiceBookingRepository bookings = mock(ServiceBookingRepository.class);
    final EventDirectoryClient events = mock(EventDirectoryClient.class);
    final NotificationClient notifications = mock(NotificationClient.class);
    final MarketplaceSettingRepository settingsRepo = mock(MarketplaceSettingRepository.class);
    final MarketplaceSettingsService settings = new MarketplaceSettingsService(settingsRepo);
    final BookingAcceptanceService service = new BookingAcceptanceService(bookings, events, settings, notifications, mock(JdbcTemplate.class), mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
    final ServiceBooking booking = ServiceBooking.builder().id("B1").organizerId("O1").vendorId("V1").eventId("E1").serviceName("service").eventName("event").build();
    @Test void settingDefaultsAndValidation() {
        assertEquals(72, settings.windowHours());
        for (String value : List.of("0", "721", "abc")) assertEquals(400, assertThrows(ResponseStatusException.class, () -> settings.put(Map.of(MarketplaceSettingsService.KEY, value), "admin")).getStatusCode().value());
        assertThrows(ResponseStatusException.class, () -> settings.put(Map.of("unknown", "72"), "admin"));
        assertEquals("24", settings.put(Map.of(MarketplaceSettingsService.KEY, "24"), "admin").get(MarketplaceSettingsService.KEY));
    }
    @Test void completesAndExpiresOnlyWhenGuardWins() {
        when(bookings.completionCandidates(any())).thenReturn(List.of(booking));
        when(bookings.expiryCandidates(any())).thenReturn(List.of());
        Instant past = Instant.now().minusSeconds(30);
        when(events.getEvent("E1")).thenReturn(new EventDirectoryClient.EventDetails("E1", "O1", "event", "COMPLETED", null, null, null, past, past));
        when(bookings.complete(eq("B1"), any(), any())).thenReturn(1, 0);
        service.completeAndExpire(); service.completeAndExpire();
        var sentId = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications, times(1)).sendEvent(sentId.capture(), eq("booking.completed"), argThat(p -> p.containsKey("acceptanceDeadline")));
        assertEquals(eventId("booking.completed"), sentId.getValue());
        assertEquals(sentId.getValue(), UUID.fromString(sentId.getValue()).toString());
        verify(bookings, times(2)).complete(eq("B1"), any(), any());
    }
    @Test void expiryUsesGuardAndNotifiesOnce() {
        booking.setEventStartAt(Instant.now().minusSeconds(10));
        when(bookings.completionCandidates(any())).thenReturn(List.of()); when(bookings.expiryCandidates(any())).thenReturn(List.of(booking));
        when(bookings.expire(eq("B1"), any(), anyString())).thenReturn(1, 0);
        service.completeAndExpire(); service.completeAndExpire();
        verify(notifications, times(1)).sendEvent(eq(eventId("booking.expired")), eq("booking.expired"), argThat(p -> "Hết hạn: chưa đặt cọc trước khi sự kiện bắt đầu".equals(p.get("reason"))));
    }
    @Test void completionRequiresLiveCompletedEventAndUsesCurrentWindow() {
        when(bookings.completionCandidates(any())).thenReturn(List.of(booking));
        Instant past = Instant.now().minusSeconds(30);
        when(events.getEvent("E1")).thenReturn(
            new EventDirectoryClient.EventDetails("E1", "O1", "event", "PUBLISHED", null, null, null, past, past),
            new EventDirectoryClient.EventDetails("E1", "O1", "event", "COMPLETED", null, null, null, past, past));
        when(bookings.complete(eq("B1"), any(), any())).thenReturn(1);
        service.completeAndExpire();
        verify(bookings, never()).complete(anyString(), any(), any());
        service.completeAndExpire();
        verify(bookings).complete(eq("B1"), any(), argThat(deadline -> deadline.isAfter(past.plusSeconds(72 * 3600))));
    }
    @Test void expiryChecksLiveStartWhenSnapshotIsMissing() {
        when(bookings.expiryCandidates(any())).thenReturn(List.of(booking));
        Instant past = Instant.now().minusSeconds(30);
        when(events.getEvent("E1")).thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE))
            .thenReturn(new EventDirectoryClient.EventDetails("E1", "O1", "event", "PUBLISHED", null, null, null, past, past));
        when(bookings.expire(eq("B1"), any(), anyString())).thenReturn(1);
        service.completeAndExpire();
        verify(bookings, never()).expire(anyString(), any(), anyString());
        service.completeAndExpire();
        verify(notifications).sendEvent(eq(eventId("booking.expired")), eq("booking.expired"), anyMap());
    }
    @Test void autoAcceptNotifiesOnlyRowsReturnedByGuardedUpdate() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        BookingAcceptanceService job = new BookingAcceptanceService(bookings, events, settings, notifications, jdbc, mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
        java.sql.ResultSet row = mock(java.sql.ResultSet.class);
        when(row.getString("id")).thenReturn("B1"); when(row.getString("service_name")).thenReturn("service");
        when(row.getString("event_id")).thenReturn("E1"); when(row.getString("event_name")).thenReturn("event");
        when(row.getString("organizer_id")).thenReturn("O1"); when(row.getString("vendor_id")).thenReturn("V1");
        doAnswer(call -> { ((org.springframework.jdbc.core.RowCallbackHandler) call.getArgument(1)).processRow(row); return null; })
            .doNothing().when(jdbc).query(anyString(), any(org.springframework.jdbc.core.RowCallbackHandler.class), any(), any());
        job.autoAccept(); job.autoAccept();
        verify(notifications, times(1)).sendEvent(eq(eventId("booking.auto-accepted")), eq("booking.auto-accepted"), argThat(p -> "O1".equals(p.get("organizerId")) && "V1".equals(p.get("vendorId"))));
    }
    @Test void responsesRequireOwnerReasonAndGuard() {
        Jwt jwt = mock(Jwt.class); when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER"); when(jwt.getClaimAsString("userId")).thenReturn("O1");
        when(bookings.findById("B1")).thenReturn(Optional.of(booking));
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.respond("B1", " ", true, jwt)).getStatusCode().value());
        when(bookings.respond(eq("B1"), eq("O1"), any(), anyString(), any(), any(), any())).thenReturn(1, 0);
        service.respond("B1", null, false, jwt);
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.respond("B1", "reason", true, jwt)).getStatusCode().value());
        verify(notifications).sendEvent(eq(eventId("booking.work-accepted")), eq("booking.work-accepted"), anyMap());
        when(jwt.getClaimAsString("userId")).thenReturn("other");
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> service.respond("B1", null, false, jwt)).getStatusCode().value());
    }
    @Test void disputeNotifiesOnlyAfterGuardSucceeds() {
        Jwt jwt = mock(Jwt.class);
        when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER");
        when(jwt.getClaimAsString("userId")).thenReturn("O1");
        when(bookings.findById("B1")).thenReturn(Optional.of(booking));
        when(bookings.respond(eq("B1"), eq("O1"), any(), eq("DISPUTED"), isNull(), eq("Lý do"), any())).thenReturn(1, 0);
        service.respond("B1", "Lý do", true, jwt);
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.respond("B1", "Lý do", true, jwt)).getStatusCode().value());
        verify(notifications).sendEvent(eq(eventId("booking.disputed")), eq("booking.disputed"),
            argThat(p -> "Lý do".equals(p.get("reason")) && "V1".equals(p.get("vendorId"))));
    }
}
