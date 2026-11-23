package com.prestigeplanner.payment.provider;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.payos.PayOS;
import vn.payos.core.ClientOptions;
import vn.payos.exception.NotFoundException;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkRequest;
import vn.payos.model.v2.paymentRequests.CreatePaymentLinkResponse;
import vn.payos.model.v2.paymentRequests.PaymentLink;
import vn.payos.model.v2.paymentRequests.PaymentLinkItem;
import vn.payos.model.v2.paymentRequests.PaymentLinkStatus;
import vn.payos.model.webhooks.WebhookData;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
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
public class PayOsPaymentStrategy implements PaymentProvider {
    private static final Logger log = LoggerFactory.getLogger(PayOsPaymentStrategy.class);

    /** PayOS reports success in the payload's {@code code} field as this string, not as a boolean. */
    private static final String SUCCESS_CODE = "00";

    /** PayOS sends local time in its documented sample, without an offset. */
    private static final DateTimeFormatter PAYOS_LOCAL_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId PAYOS_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final PayOS payOS;
    private final ObjectMapper json;
    private final String returnUrl;
    private final String cancelUrl;
    private final String bookingReturnUrl;
    private final String bookingCancelUrl;
    private final Duration webhookMaxAge;
    private final Duration linkExpiry;

    public PayOsPaymentStrategy(
            @Value("${prestigeplanner.payment.payos.client-id}") String clientId,
            @Value("${prestigeplanner.payment.payos.api-key}") String apiKey,
            @Value("${prestigeplanner.payment.payos.checksum-key}") String checksumKey,
            @Value("${prestigeplanner.payment.payos.return-url}") String returnUrl,
            @Value("${prestigeplanner.payment.payos.cancel-url}") String cancelUrl,
            @Value("${prestigeplanner.payment.payos.webhook-max-age-seconds}") long webhookMaxAgeSeconds,
            @Value("${prestigeplanner.payment.payos.expiry-minutes:30}") long expiryMinutes,
            ObjectMapper json) {
        this(clientId, apiKey, checksumKey, returnUrl, cancelUrl, webhookMaxAgeSeconds, expiryMinutes, json,
                "http://localhost:5173/organizer/services/booking-payment-result?status=success",
                "http://localhost:5173/organizer/services/booking-payment-result?status=cancel");
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PayOsPaymentStrategy(
            @Value("${prestigeplanner.payment.payos.client-id}") String clientId,
            @Value("${prestigeplanner.payment.payos.api-key}") String apiKey,
            @Value("${prestigeplanner.payment.payos.checksum-key}") String checksumKey,
            @Value("${prestigeplanner.payment.payos.return-url}") String returnUrl,
            @Value("${prestigeplanner.payment.payos.cancel-url}") String cancelUrl,
            @Value("${prestigeplanner.payment.payos.webhook-max-age-seconds}") long webhookMaxAgeSeconds,
            @Value("${prestigeplanner.payment.payos.expiry-minutes:30}") long expiryMinutes,
            ObjectMapper json,
            @Value("${prestigeplanner.payment.payos.booking-return-url:http://localhost:5173/organizer/services/booking-payment-result?status=success}") String bookingReturnUrl,
            @Value("${prestigeplanner.payment.payos.booking-cancel-url:http://localhost:5173/organizer/services/booking-payment-result?status=cancel}") String bookingCancelUrl) {
        requireCredential(clientId, "PAYOS_CLIENT_ID");
        requireCredential(apiKey, "PAYOS_API_KEY");
        requireCredential(checksumKey, "PAYOS_CHECKSUM_KEY");
        this.payOS = new PayOS(ClientOptions.builder()
                .clientId(clientId)
                .apiKey(apiKey)
                .checksumKey(checksumKey)
                .build());
        this.json = json;
        this.bookingReturnUrl = bookingReturnUrl;
        this.bookingCancelUrl = bookingCancelUrl;
        this.returnUrl = returnUrl;
        this.cancelUrl = cancelUrl;
        this.webhookMaxAge = Duration.ofSeconds(webhookMaxAgeSeconds);
        this.linkExpiry = Duration.ofMinutes(Math.max(1, expiryMinutes));
    }

    /** PayOS is the only provider, so an empty credential is a deployment error, not a runtime 400. */
    private static void requireCredential(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required: PayOS is the only payment provider");
        }
    }

    @Override
    public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description) {
        return create(registrationId, eventId, orderCodeFor(registrationId), amount);
    }

    @Override
    public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description, String providerOrderCode) {
        return create(registrationId, eventId, parsePreparedCode(providerOrderCode), amount);
    }

    /**
     * PayOS order codes are deterministic from the registration (and from the abandoned code for a
     * replacement), so payment-service can reserve the local row before making the network call. Later
     * attempts step forward deterministically when the first code is already taken.
     */
    @Override
    public String prepareOrderCode(UUID registrationId, String abandonedOrderCode, int attempt) {
        long base = abandonedOrderCode == null || abandonedOrderCode.isBlank()
                ? orderCodeFor(registrationId)
                : replacementOrderCode(registrationId, abandonedOrderCode);
        return String.valueOf(Math.floorMod(base + Math.max(0, attempt), ORDER_CODE_SPACE));
    }

    @Override
    public String prepareOrderCode(UUID registrationId, String abandonedOrderCode) {
        return prepareOrderCode(registrationId, abandonedOrderCode, 0);
    }

    private static long parsePreparedCode(String providerOrderCode) {
        try {
            return Math.floorMod(Long.parseLong(providerOrderCode.trim()), ORDER_CODE_SPACE);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Not a usable PayOS order code: " + providerOrderCode, invalid);
        }
    }

    /**
     * A dead link keeps its order code at PayOS, so the replacement needs a new one. It is derived from the
     * abandoned code, which makes a retry of the same dead link land on the same replacement instead of
     * minting a second one.
     */
    @Override
    public PaymentAuthorization replace(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                        BigDecimal amount, String description, String abandonedOrderCode) {
        return create(registrationId, eventId, replacementOrderCode(registrationId, abandonedOrderCode), amount);
    }

    @Override
    public PaymentAuthorization replace(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                        BigDecimal amount, String description, String abandonedOrderCode,
                                        String providerOrderCode) {
        return create(registrationId, eventId, parsePreparedCode(providerOrderCode), amount);
    }

    @Override
    public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description, String providerOrderCode, PaymentContext context) {
        return create(registrationId, eventId, parsePreparedCode(providerOrderCode), amount, context);
    }

    @Override
    public PaymentAuthorization replace(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                        BigDecimal amount, String description, String abandonedOrderCode,
                                        String providerOrderCode, PaymentContext context) {
        return create(registrationId, eventId, parsePreparedCode(providerOrderCode), amount, context);
    }

    String redirectUrl(boolean cancel, UUID registrationId, UUID eventId, PaymentContext context) {
        if (context.isBooking()) {
            String base = cancel ? bookingCancelUrl : bookingReturnUrl;
            return base + (base.contains("?") ? "&" : "?") + "bookingId="
                    + java.net.URLEncoder.encode(context.bookingId(), java.nio.charset.StandardCharsets.UTF_8);
        }
        return dynamicUrl(cancel ? cancelUrl : returnUrl, registrationId, eventId);
    }

    private PaymentAuthorization create(UUID registrationId, UUID eventId, long orderCode, BigDecimal amount) {
        return create(registrationId, eventId, orderCode, amount, PaymentContext.TICKET);
    }

    private PaymentAuthorization create(UUID registrationId, UUID eventId, long orderCode, BigDecimal amount,
                                        PaymentContext context) {
        if (amount.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("PayOS settles whole dong, and this amount is not whole: " + amount);
        }
        long dong = amount.longValueExact();
        String effectiveReturnUrl = redirectUrl(false, registrationId, eventId, context);
        String effectiveCancelUrl = redirectUrl(true, registrationId, eventId, context);
        String itemName = !context.isBooking() ? "Ticket" : switch (context.paymentKind()) {
            case "DEPOSIT" -> "Booking deposit";
            case "SHORTFALL" -> "Booking shortfall";
            default -> throw new IllegalArgumentException("Unsupported booking payment kind");
        };
        CreatePaymentLinkRequest request = CreatePaymentLinkRequest.builder()
                .orderCode(orderCode)
                .amount(dong)
                .description(description(orderCode, context))
                .item(PaymentLinkItem.builder().name(itemName).quantity(1).price(dong).build())
                .returnUrl(effectiveReturnUrl)
                .cancelUrl(effectiveCancelUrl)
                // The registration is released on a timer, so the link must stop accepting money on the
                // same timer. Without this a payer could still pay an abandoned order long after it was
                // cancelled, leaving captured money with no ticket.
                .expiredAt(Instant.now().plus(linkExpiry).getEpochSecond())
                .build();
        try {
            CreatePaymentLinkResponse response = payOS.paymentRequests().create(request);
            return new PaymentAuthorization(
                    String.valueOf(orderCode),
                    "PENDING",
                    response.getCheckoutUrl(),
                    "Redirect to the PayOS checkout page",
                    response.getQrCode(),
                    response.getAccountNumber(),
                    response.getAccountName(),
                    response.getBin(),
                    response.getAmount(),
                    response.getDescription(),
                    response.getOrderCode(),
                    response.getExpiredAt());
        } catch (Exception e) {
            throw new IllegalStateException("PayOS would not create a payment link for registration "
                    + registrationId, e);
        }
    }

    @Override
    public void cancel(String providerOrderCode, String reason) {
        long orderCode;
        try {
            orderCode = Long.parseLong(providerOrderCode.trim());
        } catch (RuntimeException notOurs) {
            throw new IllegalArgumentException("Not a PayOS order code: " + providerOrderCode, notOurs);
        }
        String cancellationReason = reason == null || reason.isBlank()
                ? "Registration cancelled"
                : reason;
        try {
            PaymentLink link = payOS.paymentRequests().cancel(orderCode, cancellationReason);
            if (link != null && PaymentLinkStatus.PAID == link.getStatus()) {
                // PayOS accepted the request but reports the payment already moved. The caller must not
                // write CANCELLED over a successful payment; it has to settle and refund it instead.
                throw new IllegalStateException("PayOS reports payment " + providerOrderCode + " as already paid");
            }
        } catch (NotFoundException absent) {
            // The link is gone, so there is nothing left that can take money.
            log.info("PayOS has no payment link {} to cancel", providerOrderCode);
        } catch (IllegalStateException alreadyPaid) {
            throw alreadyPaid;
        } catch (Exception e) {
            throw new IllegalStateException("PayOS would not cancel payment " + providerOrderCode, e);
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
        if (registrationPing(data)) {
            // PayOS probes the URL when it is registered with a sample transaction that has no timestamp.
            log.info("Ignoring PayOS webhook URL probe (orderCode={})", data.getOrderCode());
            return WebhookVerification.acknowledged();
        }
        Instant occurredAt = parseTransactionTime(data.getTransactionDateTime());
        if (occurredAt == null) {
            log.warn("PayOS webhook with an unreadable transaction time: '{}'",
                    data.getTransactionDateTime());
            return WebhookVerification.invalid("the signed webhook carries no readable transaction time");
        }
        if (stale(occurredAt, Instant.now(), webhookMaxAge)) {
            // The fixed 2023 sample PayOS uses to prove the URL lands here. The window is deliberately
            // wide: a real delivery can be old because the gateway retried after our own 5xx. Return
            // its fields so the caller can record it; a 2xx still stops the retry.
            return WebhookVerification.acknowledged(WebhookVerification.STALE, data.getReference(),
                    String.valueOf(data.getOrderCode()),
                    data.getAmount() == null ? null : BigDecimal.valueOf(data.getAmount()));
        }
        return WebhookVerification.valid(data.getReference(), String.valueOf(data.getOrderCode()),
                BigDecimal.valueOf(data.getAmount()),
                SUCCESS_CODE.equals(data.getCode()) ? WebhookVerification.PAID : WebhookVerification.FAILED);
    }

    /**
     * Asks PayOS what became of a payment this service created. The order code is the id both sides already
     * share, so no extra state is needed to reconcile a delivery that never arrived.
     */
    @Override
    public Optional<Snapshot> inspect(String providerOrderCode) {
        if (providerOrderCode == null || providerOrderCode.isBlank()) return Optional.empty();
        long orderCode;
        try {
            orderCode = Long.parseLong(providerOrderCode.trim());
        } catch (NumberFormatException notOurs) {
            // Something that is not a PayOS order code cannot be a payment PayOS holds.
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(snapshot(payOS.paymentRequests().get(orderCode)));
        } catch (NotFoundException absent) {
            return Optional.empty();
        } catch (RuntimeException unreachable) {
            // Anything else is PayOS being unreachable or unhappy, which says nothing about the payment.
            // Rethrowing keeps the caller from writing "not paid" over a question it never got an answer to.
            throw new IllegalStateException("PayOS would not report payment " + providerOrderCode, unreachable);
        }
    }

    /**
     * PayOS's status names, folded into the five the rest of the service reasons about. UNDERPAID is not a
     * settlement and not a dead link — the payer can still top it up — so it stays PENDING.
     */
    static Snapshot snapshot(PaymentLink link) {
        if (link == null) return null;
        BigDecimal paid = link.getAmountPaid() != null ? BigDecimal.valueOf(link.getAmountPaid())
                : link.getAmount() != null ? BigDecimal.valueOf(link.getAmount()) : null;
        return new Snapshot(state(link.getStatus()), paid, settlementReference(link));
    }

    private static String state(PaymentLinkStatus status) {
        if (status == null) return Snapshot.PENDING;
        return switch (status) {
            case PAID -> Snapshot.PAID;
            case EXPIRED -> Snapshot.EXPIRED;
            case CANCELLED -> Snapshot.CANCELLED;
            case FAILED -> Snapshot.FAILED;
            case PENDING, PROCESSING, UNDERPAID -> Snapshot.PENDING;
        };
    }

    /**
     * The reference PayOS puts on the transfer, which is exactly what its webhook carries. Choosing it here
     * is what makes a settlement found by reconciliation and the same settlement announced by a webhook
     * recognise each other.
     */
    private static String settlementReference(PaymentLink link) {
        if (link.getTransactions() == null) return null;
        return link.getTransactions().stream()
                .map(vn.payos.model.v2.paymentRequests.Transaction::getReference)
                .filter(reference -> reference != null && !reference.isBlank())
                .findFirst()
                .orElse(null);
    }

    @Override
    public String providerName() {
        return "PAYOS";
    }

    /**
     * Tells PayOS where to deliver webhooks. Re-running this is how a rotated tunnel or hostname is
     * adopted, and PayOS treats the last confirmed URL as the live one.
     */
    public void confirmWebhook(String webhookUrl) {
        payOS.webhooks().confirm(webhookUrl);
    }

    /**
     * Whether a signed delivery is old enough to be the gateway's fixed registration sample. This is not
     * replay protection: the signature, the unique gateway event id and the conditional capture already
     * make a replayed payment harmless. The age check only keeps the 2023 sample from being treated as a
     * real sale; the window is wide enough that PayOS retries after our own 5xx still post normally.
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

    static Instant parseTransactionTime(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ignored) {
            // Fall through to PayOS's documented local-time form.
        }
        try {
            return LocalDateTime.parse(value, PAYOS_LOCAL_TIME).atZone(PAYOS_ZONE).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /**
     * PayOS proves the URL is reachable by sending a signed sample transaction. A signed body without
     * any transaction time cannot be dated or posted, so it is acknowledged and ignored.
     */
    static boolean registrationPing(WebhookData data) {
        return data != null
                && (data.getTransactionDateTime() == null || data.getTransactionDateTime().isBlank());
    }

    static long orderCodeFor(UUID registrationId) {
        long mixed = registrationId.getMostSignificantBits() ^ registrationId.getLeastSignificantBits();
        return Math.floorMod(mixed, ORDER_CODE_SPACE);
    }

    /**
     * The next code in this registration's sequence, derived from the code being abandoned so a retry of
     * the same dead link asks for the same replacement. A code that is not in the sequence (a legacy or
     * foreign value) still moves one step forward rather than wrapping back onto the abandoned code.
     */
    static long replacementOrderCode(UUID registrationId, String abandonedOrderCode) {
        long base = orderCodeFor(registrationId);
        long abandoned = parseOrderCode(abandonedOrderCode, base);
        long offset = Math.floorMod(abandoned - base, ORDER_CODE_SPACE);
        return Math.floorMod(base + offset + 1, ORDER_CODE_SPACE);
    }

    private static long parseOrderCode(String value, long fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Math.floorMod(Long.parseLong(value.trim()), ORDER_CODE_SPACE);
        } catch (NumberFormatException notOurs) {
            return fallback;
        }
    }

    /**
     * PayOS caps this field and shows it to the payer on their bank statement, so it is built here rather
     * than forwarded from the caller's free text.
     */
    private static String description(long orderCode, PaymentContext context) {
        if (!context.isBooking()) return "Ticket " + orderCode;
        return switch (context.paymentKind()) {
            case "DEPOSIT" -> "Deposit";
            case "SHORTFALL" -> "Shortfall";
            default -> throw new IllegalArgumentException("Unsupported booking payment kind");
        };
    }

    public static String dynamicUrl(String base, UUID registrationId, UUID eventId) {
        if (base == null || base.isBlank()) return base;
        String url = base;
        if (registrationId != null && !url.contains("registrationId=")) {
            url += (url.contains("?") ? "&" : "?") + "registrationId=" + registrationId;
        }
        if (eventId != null && !url.contains("eventId=")) {
            url += (url.contains("?") ? "&" : "?") + "eventId=" + eventId;
        }
        return url;
    }
}
