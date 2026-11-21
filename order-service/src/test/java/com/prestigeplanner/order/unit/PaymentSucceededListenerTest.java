package com.prestigeplanner.order.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.kafka.consumer.EventCancelledListener;
import com.prestigeplanner.order.kafka.consumer.PaymentSucceededListener;
import com.prestigeplanner.order.service.OrderApplicationService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class PaymentSucceededListenerTest {
    @Test
    void aRefundRequiredEventCreatesARefundWorkItemInsteadOfConfirmingTheBooking() throws Exception {
        OrderApplicationService orders = mock(OrderApplicationService.class);
        PaymentSucceededListener listener = new PaymentSucceededListener(orders, new ObjectMapper());
        UUID registrationId = UUID.randomUUID();
        String event = """
                {"eventType":"payment.refund-required","payload":{"registrationId":"%s",
                 "amount":12.34,"reason":"Payment received after cancellation with an amount mismatch"}}
                """.formatted(registrationId);

        listener.consume(event);

        verify(orders).refundAfterPayment(registrationId, new BigDecimal("12.34"),
                "Payment received after cancellation with an amount mismatch");
    }

    @Test
    void aFailedPaymentEventClosesThePendingRegistration() throws Exception {
        OrderApplicationService orders = mock(OrderApplicationService.class);
        PaymentSucceededListener listener = new PaymentSucceededListener(orders, new ObjectMapper());
        UUID registrationId = UUID.randomUUID();
        String event = """
                {"eventType":"payment.failed","payload":{"registrationId":"%s",
                 "providerOrderCode":"123456","gatewayStatus":"FAILED"}}
                """.formatted(registrationId);

        listener.consume(event);

        verify(orders).cancelAfterPaymentFailure(registrationId);
    }

    @Test
    void anUnrelatedEventIsIgnoredWithoutLookingForAPayload() throws Exception {
        OrderApplicationService orders = mock(OrderApplicationService.class);
        PaymentSucceededListener listener = new PaymentSucceededListener(orders, new ObjectMapper());

        listener.consume("{\"eventType\":\"registration.confirmed\"}");

        verifyNoInteractions(orders);
    }

    /** An admin-cancelled event reaches order-service; other event lifecycle messages are ignored. */
    @Test
    void anEventCancelledMessageCancelsTheEventsOrders() throws Exception {
        OrderApplicationService orders = mock(OrderApplicationService.class);
        EventCancelledListener listener = new EventCancelledListener(orders, new ObjectMapper());
        UUID eventId = UUID.randomUUID();

        listener.consume("""
                {"eventType":"EventPublished","payload":{"eventId":"%s"}}
                """.formatted(eventId));
        verifyNoInteractions(orders);

        listener.consume("""
                {"eventType":"EventCancelled","payload":{"eventId":"%s","organizerId":"%s",
                 "reason":"Suspended by admin"}}
                """.formatted(eventId, UUID.randomUUID()));
        verify(orders).cancelForEvent(eventId, "Suspended by admin");
    }
}
