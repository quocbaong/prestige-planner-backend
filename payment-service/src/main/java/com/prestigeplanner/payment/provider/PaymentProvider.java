package com.prestigeplanner.payment.provider;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * The payment service's whole view of a payment gateway: create a payment, and answer whether a webhook
 * really came from that gateway.
 *
 * <p>{@code verifyWebhook} has no {@code default} on purpose. A default that returned a valid verdict
 * would make "forgot to implement verification" the quiet choice — the provider would still be
 * registered, still accept webhooks, and still mark money as arrived. Making the compiler demand an
 * answer is the point of the port.
 */
public interface PaymentProvider {
    PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                   BigDecimal amount, String description);

    /**
     * @param rawBody the request body exactly as it arrived, before anything on our side has parsed it
     * @param headers the request headers; a gateway that signs in a header reads them here, a gateway
     *                that signs inside the body (PayOS) ignores them
     * @return a verdict, never {@code null}; a refusal carries a reason and no event fields
     */
    WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers);

    String providerName();
}
