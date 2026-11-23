package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.entity.NotificationEntity;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingNotificationTest {
    private final InboxEventRepository inbox = mock(InboxEventRepository.class);
    private final NotificationRepository rows = mock(NotificationRepository.class);
    private final EmailDeliveryService emails = mock(EmailDeliveryService.class);
    private final UserDirectoryClient users = mock(UserDirectoryClient.class);
    private final NotificationEventService service = new NotificationEventService(inbox, rows, emails,
            mock(OtpChallengeService.class), null, users, "http://localhost");
    private final UUID eventId = UUID.randomUUID(), organizer = UUID.randomUUID(), vendor = UUID.randomUUID();
    private final UUID admin = UUID.randomUUID(), secondAdmin = UUID.randomUUID();

    private InternalEventRequest event(String type, String outcome, int shortfall) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bookingId", "BKG-001");
        payload.put("eventId", "event-123");
        payload.put("organizerId", organizer.toString());
        payload.put("vendorId", vendor.toString());
        payload.put("amount", 500);
        payload.put("shortfallAmount", shortfall);
        payload.put("acceptanceDeadline", "2026-11-25T10:00:00Z");
        payload.put("reason", "Chưa hoàn thành");
        payload.put("outcome", outcome);
        payload.put("note", "Ghi chú xử lý");
        return InternalEventRequest.builder().eventId(eventId).eventType(type).payload(payload).build();
    }

    @ParameterizedTest
    @CsvSource({
            "booking.shortfall-requested,organizer", "booking.shortfall-reminder,organizer",
            "booking.shortfall-reminder.admin,admins", "booking.completed,both",
            "booking.auto-accepted,both", "booking.work-accepted,vendor", "booking.disputed,vendorAdmins",
            "booking.expired,both", "booking.dispute-resolved,both", "booking.settled,both",
            "booking.deposit-forfeited,both", "booking.deposit-refund-pending,organizer",
            "booking.deposit-refunded,organizer"})
    void routesEveryNoticeOnceWithoutEmail(String type, String target) {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1, 0);
        if (target.contains("dmins")) when(users.recipients("ADMIN")).thenReturn(List.of(
                new UserDirectoryClient.Recipient(admin, "a", "A", "ADMIN"),
                new UserDirectoryClient.Recipient(secondAdmin, "b", "B", "ADMIN")));
        var request = event(type, "PAY_VENDOR", 100);
        service.accept(request);
        service.accept(request);
        Set<UUID> expected = switch (target) {
            case "organizer" -> Set.of(organizer);
            case "vendor" -> Set.of(vendor);
            case "both" -> Set.of(organizer, vendor);
            case "admins" -> Set.of(admin, secondAdmin);
            default -> Set.of(vendor, admin, secondAdmin);
        };
        ArgumentCaptor<NotificationEntity> saved = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(rows, times(expected.size())).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(NotificationEntity::getUserId).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(saved.getAllValues()).allSatisfy(row -> {
            assertThat(row.getSourceEventId()).isEqualTo(eventId);
            assertThat(row.getBody()).contains("BKG-001");
            assertThat(row.getData()).containsEntry("eventId", "event-123");
        });
        verify(inbox).incrementDelivery(eventId);
        verifyNoInteractions(emails);
        if (target.contains("dmins")) verify(users).recipients("ADMIN");
        else verifyNoInteractions(users);
        Map<UUID, NotificationEntity> byUser = new HashMap<>();
        saved.getAllValues().forEach(row -> byUser.put(row.getUserId(), row));
        switch (type) {
            case "booking.shortfall-requested", "booking.shortfall-reminder" -> assertThat(byUser.get(organizer).getBody()).contains("100", "Phần còn thiếu", "Đơn thuê của tôi");
            case "booking.shortfall-reminder.admin" -> assertThat(byUser.get(admin).getBody()).contains("100");
            case "booking.completed" -> {
                assertThat(byUser.get(organizer).getBody()).contains("2026-11-25T10:00:00Z", "khiếu nại");
                assertThat(byUser.get(vendor).getBody()).contains("chờ nhà tổ chức nghiệm thu");
            }
            case "booking.disputed" -> assertThat(byUser.get(admin).getBody()).contains("Chưa hoàn thành");
            case "booking.dispute-resolved" -> assertThat(byUser.get(organizer).getBody()).contains("thanh toán cho nhà cung cấp", "Ghi chú xử lý");
            case "booking.settled" -> {
                assertThat(byUser.get(vendor).getBody()).contains("500", "ghi có");
                assertThat(byUser.get(organizer).getBody()).contains("500", "100", "tiền vé");
            }
            case "booking.deposit-refunded" -> assertThat(byUser.get(organizer).getBody()).contains("500", "Ghi chú xử lý");
            default -> { }
        }
    }

    @Test void refundOutcomeAndZeroShortfallAreRenderedCorrectly() {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        service.accept(event("booking.dispute-resolved", "REFUND_ORGANIZER", 0));
        service.accept(event("booking.settled", "PAY_VENDOR", 0));
        ArgumentCaptor<NotificationEntity> saved = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(rows, times(4)).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getBody()).contains("hoàn cọc cho nhà tổ chức", "Ghi chú xử lý");
        assertThat(saved.getAllValues().get(3).getBody()).doesNotContain("Phần còn thiếu");
        verifyNoInteractions(emails);
    }

    @Test void settlementShowsEachRecipientTheirOwnAmount() {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        var request = event("booking.settled", "PAY_VENDOR", 0);
        request.getPayload().put("vendorAmount", 27);
        request.getPayload().put("organizerAmount", 20);
        service.accept(request);
        ArgumentCaptor<NotificationEntity> saved = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(rows, times(2)).save(saved.capture());
        Map<UUID, NotificationEntity> byUser = new HashMap<>();
        saved.getAllValues().forEach(row -> byUser.put(row.getUserId(), row));
        assertThat(byUser.get(vendor).getBody()).contains("27 VND").doesNotContain("20 VND", "500 VND");
        assertThat(byUser.get(organizer).getBody()).contains("20 VND").doesNotContain("27 VND", "500 VND");
        verifyNoInteractions(emails);
    }

    @Test void adminLookupFailureIsRetriedByCaller() {
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        when(users.recipients("ADMIN")).thenThrow(new UserDirectoryUnavailableException("ADMIN", new RuntimeException()));
        assertThatThrownBy(() -> service.accept(event("booking.disputed", "PAY_VENDOR", 100)))
                .isInstanceOf(UserDirectoryUnavailableException.class);
        verifyNoInteractions(rows, emails);
    }
}
