package com.prestigeplanner.order.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.prestigeplanner.order.dto.response.RefundRequestResponse;
import com.prestigeplanner.order.entity.RefundRequest;
import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.repository.RefundRequestRepository;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.PaymentProvider;
import com.prestigeplanner.order.service.impl.RefundAdminServiceImpl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class RefundAdminServiceTest {
    private final RefundRequestRepository refunds = org.mockito.Mockito.mock(RefundRequestRepository.class);
    private final RegistrationRepository registrations =
            org.mockito.Mockito.mock(RegistrationRepository.class);
    private final PaymentProvider payment = org.mockito.Mockito.mock(PaymentProvider.class);
    private final RefundAdminServiceImpl service = new RefundAdminServiceImpl(refunds, registrations, payment);

    @Test
    void queueJoinsTheRegistrationContextOperatorsNeed() {
        UUID refundId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-10-01T10:00:00Z");
        RefundRequest refund = RefundRequest.builder()
                .id(refundId)
                .registrationId(registrationId)
                .amount(new BigDecimal("50.00"))
                .reason("Payment received while the registration was being cancelled")
                .status("REQUIRED")
                .createdAt(createdAt)
                .build();
        Registration registration = Registration.builder()
                .id(registrationId)
                .eventId(eventId)
                .attendeeId(attendeeId)
                .attendeeName("Alice")
                .attendeeEmail("alice@example.com")
                .status("CANCELLED")
                .build();
        when(refunds.findByStatusOrderByCreatedAtAsc("REQUIRED")).thenReturn(List.of(refund));
        when(registrations.findAllById(Set.of(registrationId))).thenReturn(List.of(registration));

        List<RefundRequestResponse> queue = service.queue("required");

        assertThat(queue).hasSize(1);
        RefundRequestResponse row = queue.get(0);
        assertThat(row.getId()).isEqualTo(refundId);
        assertThat(row.getEventId()).isEqualTo(eventId);
        assertThat(row.getAttendeeId()).isEqualTo(attendeeId);
        assertThat(row.getAttendeeName()).isEqualTo("Alice");
        assertThat(row.getAttendeeEmail()).isEqualTo("alice@example.com");
        assertThat(row.getRegistrationStatus()).isEqualTo("CANCELLED");
        assertThat(row.getAmount()).isEqualByComparingTo("50.00");
        assertThat(row.getCreatedAt()).isEqualTo(createdAt);
        assertThat(row.getResolvedAt()).isNull();
    }

    @Test
    void queueRejectsAnUnknownFilter() {
        IllegalArgumentException invalid =
                catchThrowableOfType(() -> service.queue("PENDING"), IllegalArgumentException.class);

        assertThat(invalid).hasMessage("Refund status must be REQUIRED, RESOLVED or ALL");
    }

    @Test
    void resolvingRecordsTheActorAndTheTrimmedNote() {
        UUID refundId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        Instant resolvedAt = Instant.parse("2026-10-02T09:00:00Z");
        RefundRequest resolved = RefundRequest.builder()
                .id(refundId)
                .registrationId(registrationId)
                .amount(new BigDecimal("50.00"))
                .reason("late payment")
                .status("RESOLVED")
                .createdAt(Instant.parse("2026-10-01T10:00:00Z"))
                .resolvedAt(resolvedAt)
                .resolvedBy(adminId)
                .resolutionNote("bank reference 123")
                .build();
        Registration registration = Registration.builder().id(registrationId).eventId(UUID.randomUUID()).build();
        RefundRequest required = RefundRequest.builder().id(refundId).registrationId(registrationId)
                .amount(new BigDecimal("50.00")).status("REQUIRED").build();
        when(refunds.resolveIfRequired(refundId, adminId, "bank reference 123")).thenReturn(1);
        when(refunds.findById(refundId)).thenReturn(Optional.of(required), Optional.of(resolved));
        when(payment.refund(registrationId, adminId, "bank reference 123")).thenReturn("REFUNDED");
        when(registrations.findById(registrationId)).thenReturn(Optional.of(registration));

        RefundRequestResponse row = service.resolve(refundId, adminId, "  bank reference 123  ");

        assertThat(row.getStatus()).isEqualTo("RESOLVED");
        assertThat(row.getResolvedBy()).isEqualTo(adminId);
        assertThat(row.getResolvedAt()).isEqualTo(resolvedAt);
        assertThat(row.getResolutionNote()).isEqualTo("bank reference 123");
        // The escrow is refunded before the work item closes, and the booking ends as REFUNDED.
        var order = inOrder(payment, refunds, registrations);
        order.verify(payment).refund(registrationId, adminId, "bank reference 123");
        order.verify(refunds).resolveIfRequired(refundId, adminId, "bank reference 123");
        order.verify(registrations).markRefunded(eq(registrationId), any());
    }

    @Test
    void aRefundPaymentServiceRefusesStaysOpen() {
        UUID refundId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        when(refunds.findById(refundId)).thenReturn(Optional.of(RefundRequest.builder()
                .id(refundId).registrationId(registrationId).status("REQUIRED").build()));
        when(payment.refund(registrationId, adminId, null)).thenThrow(
                org.springframework.web.client.HttpClientErrorException.create(HttpStatus.CONFLICT, "Conflict",
                        null, "already released".getBytes(), null));

        ResponseStatusException conflict = catchThrowableOfType(
                () -> service.resolve(refundId, adminId, null), ResponseStatusException.class);

        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(refunds, never()).resolveIfRequired(any(), any(), any());
        verify(registrations, never()).markRefunded(any(), any());
    }

    @Test
    void resolvingTwiceIsAConflictRatherThanASilentOverwrite() {
        UUID refundId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        RefundRequest resolved = RefundRequest.builder()
                .id(refundId)
                .registrationId(UUID.randomUUID())
                .status("RESOLVED")
                .build();
        when(refunds.findById(refundId)).thenReturn(Optional.of(resolved));

        ResponseStatusException conflict = catchThrowableOfType(
                () -> service.resolve(refundId, adminId, null), ResponseStatusException.class);

        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(registrations, never()).findById(resolved.getRegistrationId());
        verify(payment, never()).refund(any(), any(), any());
    }
}
