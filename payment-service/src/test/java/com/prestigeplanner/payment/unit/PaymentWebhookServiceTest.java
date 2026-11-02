package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.PaymentWebhookRepository;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.PaymentWebhookService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PaymentWebhookServiceTest {
    private final PaymentProviderService providers = mock(PaymentProviderService.class);
    private final PaymentWebhookRepository webhooks = mock(PaymentWebhookRepository.class);
    private final PaymentAuthorizationRepository authorizations = mock(PaymentAuthorizationRepository.class);
    private final PaymentFinanceService finance = mock(PaymentFinanceService.class);
    private final PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    private final PaymentWebhookService service =
            new PaymentWebhookService(providers, webhooks, authorizations, finance, outbox, new ObjectMapper());

    @Test
    void aStaleSignedDeliveryIsRecordedBeforeItIsAcknowledged() {
        PaymentProvider provider = mock(PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(provider);
        when(provider.providerName()).thenReturn("PAYOS");
        when(provider.verifyWebhook("late-body", Map.of())).thenReturn(
                WebhookVerification.acknowledged(WebhookVerification.STALE, "FT-1", "123456",
                        new BigDecimal("5000")));
        when(webhooks.insertIfNew(any(), eq("PAYOS"), eq("FT-1"), eq("123456"),
                eq(new BigDecimal("5000")), eq("STALE"), eq("STALE"))).thenReturn(1);

        service.handle("PAYOS", "late-body", Map.of());

        verify(webhooks).insertIfNew(any(), eq("PAYOS"), eq("FT-1"), eq("123456"),
                eq(new BigDecimal("5000")), eq("STALE"), eq("STALE"));
        verifyNoInteractions(authorizations, finance, outbox);
    }

    @Test
    void aStaleDeliveryWithoutAReferenceStillGetsOneAuditRow() {
        PaymentProvider provider = mock(PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(provider);
        when(provider.providerName()).thenReturn("PAYOS");
        when(provider.verifyWebhook(any(), anyMap())).thenReturn(
                WebhookVerification.acknowledged(WebhookVerification.STALE, null, "123456", null));

        service.handle("PAYOS", "late-body", Map.of());

        verify(webhooks).insertIfNew(any(), eq("PAYOS"), eq("stale:123456"), eq("123456"),
                isNull(), eq("STALE"), eq("STALE"));
    }

    @Test
    void aFailedWebhookClosesTheAuthorizationAndEmitsPaymentFailed() {
        PaymentProvider provider = mock(PaymentProvider.class);
        PaymentAuthorization authorization = PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(UUID.randomUUID())
                .provider("PAYOS")
                .providerOrderCode("123456")
                .amount(new BigDecimal("5000"))
                .status("PENDING")
                .build();
        when(providers.require("PAYOS")).thenReturn(provider);
        when(provider.providerName()).thenReturn("PAYOS");
        when(provider.verifyWebhook(any(), anyMap())).thenReturn(WebhookVerification.valid(
                "evt-failed", "123456", new BigDecimal("5000"), WebhookVerification.FAILED));
        when(webhooks.insertIfNew(any(), eq("PAYOS"), eq("evt-failed"), eq("123456"),
                eq(new BigDecimal("5000")), eq("FAILED"), isNull())).thenReturn(1);
        when(authorizations.findByProviderOrderCode("PAYOS", "123456"))
                .thenReturn(Optional.of(authorization));
        when(authorizations.markStatusIfPending(authorization.getRegistrationId(), "FAILED")).thenReturn(1);

        service.handle("PAYOS", "failed-body", Map.of());

        verify(authorizations).markStatusIfPending(authorization.getRegistrationId(), "FAILED");
        verify(outbox).append(any(), eq("payment.failed"), eq(authorization.getRegistrationId()),
                anyString());
        verify(webhooks).recordOutcome(any(UUID.class), eq("FAILED"));
    }

    @Test
    void aRegistrationProbeIsAcknowledgedWithoutWritingAnything() {
        PaymentProvider provider = mock(PaymentProvider.class);
        when(providers.require("PAYOS")).thenReturn(provider);
        when(provider.providerName()).thenReturn("PAYOS");
        when(provider.verifyWebhook(any(), anyMap())).thenReturn(WebhookVerification.acknowledged());

        service.handle("PAYOS", "probe-body", Map.of());

        verifyNoInteractions(webhooks, authorizations, finance, outbox);
    }
}
