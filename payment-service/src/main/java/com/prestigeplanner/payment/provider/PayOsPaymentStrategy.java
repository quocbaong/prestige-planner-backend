package com.prestigeplanner.payment.provider;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.payos.PayOS;
import vn.payos.core.ClientOptions;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkRequest;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkResponse;
import vn.payos.model.v2.paymentRequests.PaymentLinkItem;
import vn.payos.model.webhooks.WebhookData;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * PayOS, the platform's real gateway. Registered only when the deployment actually holds the three
 * credentials — a half-configured gateway that boots and then refuses every webhook is worse than one
 * that is absent and says so.
 *
 * <p>The signature check is the SDK's, not ours. Hand-rolling the HMAC means owning the canonical form
 * of the signed string, and getting that subtly wrong fails in the worst direction: real webhooks
 * rejected, or forged ones accepted.
 */
@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.payos.enabled", havingValue = "true")
public class PayOsPaymentStrategy implements PaymentProvider {

    /** PayOS reports success in the payload's {@code code} field as this string, not as a boolean. */
    private static final String SUCCESS_CODE = "00";

    private final PayOS payOS;
    private final ObjectMapper json;
    private final String returnUrl;
    private final String cancelUrl;
    private final Duration webhookMaxAge;

    public PayOsPaymentStrategy(
            @Value("${prestigeplanner.payment.payos.client-id}") String clientId,
            @Value("${prestigeplanner.payment.payos.api-key}") String apiKey,
            @Value("${prestigeplanner.payment.payos.checksum-key}") String checksumKey,
            @Value("${prestigeplanner.payment.payos.return-url}") String returnUrl,
            @Value("${prestigeplanner.payment.payos.cancel-url}") String cancelUrl,
            @Value("${prestigeplanner.payment.payos.webhook-max-age-seconds}") long webhookMaxAgeSeconds,
            ObjectMapper json) {
        this.payOS = new PayOS(ClientOptions.builder()
                .clientId(clientId)
                .apiKey(apiKey)
                .checksumKey(checksumKey)
                .build());
        this.json = json;
        this.returnUrl = returnUrl;
        this.cancelUrl = cancelUrl;
        this.webhookMaxAge = Duration.ofSeconds(webhookMaxAgeSeconds);
    }

    @Override
    public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description) {
        long orderCode = orderCodeFor(registrationId);
        if (amount.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("PayOS settles whole dong, and this amount is not whole: " + amount);
        }
        long dong = amount.longValueExact();
        CreatePaymentLinkRequest request = CreatePaymentLinkRequest.builder()
                .orderCode(orderCode)
                .amount(dong)
                .description(description(orderCode))
                .item(PaymentLinkItem.builder().name("Ticket").quantity(1).price(dong).build())
                .returnUrl(returnUrl)
                .cancelUrl(cancelUrl)
                .build();
        try {
            CreatePaymentLinkResponse response = payOS.paymentRequests().create(request);
            return new PaymentAuthorization(String.valueOf(orderCode), "PENDING", response.getCheckoutUrl(),
                    "Redirect to the PayOS checkout page");
        } catch (Exception e) {
            throw new IllegalStateException("PayOS would not create a payment link for registration "
                    + registrationId, e);
        }
    }

    @Override
    public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
        if (rawBody == null || rawBody.isBlank()) {
            return WebhookVerification.invalid("the webhook had no body");
        }
        WebhookData data;
        try {
            // The SDK verifies the signature over the parsed body, not over the raw bytes: PayOS signs the
            // fields of `data`, so key order in the transport does not matter and a Map is the right input.
            data = payOS.webhooks().verify(json.readValue(rawBody, new TypeReference<Map<String, Object>>() { }));
        } catch (Exception e) {
            // Nothing below this line may run on a body the signature did not cover.
            return WebhookVerification.invalid("PayOS would not vouch for this webhook: " + e);
        }
        Instant occurredAt;
        try {
            occurredAt = OffsetDateTime.parse(data.getTransactionDateTime()).toInstant();
        } catch (RuntimeException e) {
            return WebhookVerification.invalid("the signed webhook carries no readable transaction time");
        }
        if (stale(occurredAt, Instant.now(), webhookMaxAge)) {
            return WebhookVerification.invalid("the webhook is older than " + webhookMaxAge.toMinutes() + " minutes");
        }
        return WebhookVerification.valid(data.getReference(), String.valueOf(data.getOrderCode()),
                BigDecimal.valueOf(data.getAmount()),
                SUCCESS_CODE.equals(data.getCode()) ? WebhookVerification.PAID : WebhookVerification.FAILED);
    }

    @Override
    public String providerName() {
        return "PAYOS";
    }

    /**
     * Whether a webhook is too old to act on — the replay window, as a pure function so it can be tested
     * without forging a signature. A test that had to produce a signature PayOS would accept in order to
     * reach this line would be testing the SDK, not this rule.
     */
    public static boolean stale(Instant occurredAt, Instant now, Duration maxAge) {
        return Duration.between(occurredAt, now).compareTo(maxAge) > 0;
    }

    /**
     * PayOS wants a whole positive number, and it is also the key the webhook comes back with, so it must
     * be derived from the registration rather than drawn at random: a retry of the same registration has
     * to reach the same payment link, not create a second one.
     *
     * <p>Bounded to thirteen digits so that the description built from it fits the length PayOS accepts on
     * the payer's bank statement. Ten to the thirteen is far more room than this platform will ever need,
     * and two registrations colliding inside it is not a risk worth trading statement clarity for.
     */
    private static final long ORDER_CODE_SPACE = 10_000_000_000_000L;

    private static long orderCodeFor(UUID registrationId) {
        long mixed = registrationId.getMostSignificantBits() ^ registrationId.getLeastSignificantBits();
        return Math.floorMod(mixed, ORDER_CODE_SPACE);
    }

    /**
     * PayOS caps this field and shows it to the payer on their bank statement, so it is built here rather
     * than forwarded from the caller's free text.
     */
    private static String description(long orderCode) {
        return "Ticket " + orderCode;
    }
}
