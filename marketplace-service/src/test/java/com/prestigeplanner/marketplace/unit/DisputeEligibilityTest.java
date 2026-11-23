package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.*;
import com.prestigeplanner.marketplace.controller.MarketplaceObligationsController;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.*;
import com.prestigeplanner.marketplace.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DisputeEligibilityTest {
    static String eventId(String type) {
        String id = UUID.nameUUIDFromBytes((type + ":B1").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        assertEquals(id, UUID.fromString(id).toString());
        return id;
    }
    final ServiceBookingRepository repo = mock(ServiceBookingRepository.class);
    final NotificationClient notifications = mock(NotificationClient.class);
    final BookingAcceptanceService service = new BookingAcceptanceService(repo, mock(EventDirectoryClient.class), mock(MarketplaceSettingsService.class), notifications, mock(JdbcTemplate.class), mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
    final ServiceBooking b = ServiceBooking.builder().id("B1").organizerId("O1").vendorId("V1").status("DISPUTED").build();

    @Test void resolveValidationGuardAndNotification() {
        when(repo.findById("B1")).thenReturn(Optional.of(b));
        assertEquals  (400, assertThrows(ResponseStatusException.class, () -> service.resolve("B1", "PAY_VENDOR", "  ", "A1")).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.resolve("B1", "BAD", "note", "A1")).getStatusCode().value());
        when(repo.resolveDispute(eq("B1"), eq("WORK_ACCEPTED"), any(), eq("PAY_VENDOR"), eq("note"), eq("A1"), any())).thenReturn(1, 0);
        service.resolve("B1", "PAY_VENDOR", " note ", "A1");
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.resolve("B1", "PAY_VENDOR", "note", "A1")).getStatusCode().value());
        verify(notifications).sendEvent(eq(eventId("booking.dispute-resolved")), eq("booking.dispute-resolved"), argThat(p -> "O1".equals(p.get("organizerId")) && "V1".equals(p.get("vendorId")) && "PAY_VENDOR".equals(p.get("outcome")) && "note".equals(p.get("note"))));
        when(repo.resolveDispute(eq("B1"), eq("REFUNDED"), isNull(), eq("REFUND_ORGANIZER"), anyString(), eq("A1"), any())).thenReturn(1);
        service.resolve("B1", "REFUND_ORGANIZER", "refund", "A1");
    }
    @Test void eligibilityAndToken() {
        var controller = new MarketplaceObligationsController(repo, "secret");
        when(repo.findById("B1")).thenReturn(Optional.of(b));
        for (String token : Arrays.asList(null, "wrong")) assertEquals(401, assertThrows(ResponseStatusException.class, () -> controller.eligibility("B1", token)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> controller.eligibility("missing", "secret")).getStatusCode().value());
        assertEquals("WAIT", controller.eligibility("B1", "secret").outcome());
        b.setStatus("WORK_ACCEPTED"); assertEquals("SETTLE", controller.eligibility("B1", "secret").outcome());
        b.setStatus("REFUNDED"); assertEquals("Khiếu nại: hoàn tiền cho nhà tổ chức", controller.eligibility("B1", "secret").reason());
        b.setStatus("CANCELLED"); b.setCancelledBy("VENDOR"); assertEquals("WAIT", controller.eligibility("B1", "secret").outcome());
        b.setDepositPaidAt(Instant.now()); assertEquals("REFUND", controller.eligibility("B1", "secret").outcome());
        assertEquals("Nhà cung cấp hủy đơn", controller.eligibility("B1", "secret").reason());
        for (String by : List.of("ORGANIZER", "EVENT")) { b.setCancelledBy(by); assertEquals("FORFEIT", controller.eligibility("B1", "secret").outcome()); }
        b.setCancelledBy("SYSTEM"); assertEquals("WAIT", controller.eligibility("B1", "secret").outcome());
    }
}
