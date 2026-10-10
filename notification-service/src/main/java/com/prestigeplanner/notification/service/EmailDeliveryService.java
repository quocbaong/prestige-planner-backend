package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.EmailRequest;
import com.prestigeplanner.notification.entity.EmailDelivery;
import com.prestigeplanner.notification.repository.EmailDeliveryRepository;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.scheduling.annotation.Async;

import java.time.Instant;
import java.util.*;

@Slf4j
@Service
public class EmailDeliveryService {
    private final EmailDeliveryRepository deliveries;
    private final ApplicationEventPublisher events;
    private final JavaMailSender mail;
    private final EmailTemplateService templates;
    private final String from;

    public EmailDeliveryService(EmailDeliveryRepository deliveries, ApplicationEventPublisher events,
                                 JavaMailSender mail, EmailTemplateService templates,
                                 @Value("${prestigeplanner.notification.email-from:no-reply@localhost}") String from) {
        this.deliveries = deliveries; this.events = events; this.mail = mail; this.templates = templates; this.from = from;
    }

    @Transactional
    public UUID queue(EmailRequest request) {
        if (request.getTo() == null || request.getTo().isBlank()) return null;
        String key = request.getIdempotencyKey() == null || request.getIdempotencyKey().isBlank()
                ? UUID.randomUUID().toString() : request.getIdempotencyKey();
        var existing = deliveries.findByDedupeKey(key);
        if (existing.isPresent()) return existing.get().getId();
        var delivery = EmailDelivery.builder().id(UUID.randomUUID()).dedupeKey(key)
                .toAddress(request.getTo()).subject(request.getSubject()).template(request.getTemplate())
                .payload(request.getVariables() == null ? Map.of() : request.getVariables())
                .status("PENDING").attempts(0).createdAt(Instant.now()).build();
        deliveries.save(delivery);
        events.publishEvent(new EmailQueued(delivery.getId()));
        return delivery.getId();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Async
    public void afterCommit(EmailQueued event) { send(event.id()); }

    @Async
    public void send(UUID id) {
        deliveries.findById(id).ifPresent(delivery -> {
            try {
                MimeMessage message = mail.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
                helper.setFrom(from); helper.setTo(delivery.getToAddress()); helper.setSubject(delivery.getSubject());
                helper.setText(templates.render(delivery.getTemplate(), delivery.getPayload()), true);
                mail.send(message);
                delivery.setStatus("SENT"); delivery.setSentAt(Instant.now()); delivery.setAttempts(delivery.getAttempts() + 1);
                delivery.setLastError(null); delivery.setPayload(withoutOtp(delivery.getPayload()));
                deliveries.save(delivery);
                log.info("notification email sent deliveryId={} to={}", id, delivery.getToAddress());
            } catch (Exception ex) {
                delivery.setStatus("FAILED"); delivery.setAttempts(delivery.getAttempts() + 1);
                String error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                delivery.setLastError(error.substring(0, Math.min(2000, error.length())));
                delivery.setPayload(withoutOtp(delivery.getPayload()));
                deliveries.save(delivery);
                log.error("notification email failed deliveryId={} to={}", id, delivery.getToAddress(), ex);
                // Deliberately swallowed: email is a post-commit side effect.
            }
        });
    }

    /**
     * Drops the OTP from the archived variables once the delivery has reached a terminal state.
     * The rendered mail has already left, so nothing downstream needs the plaintext, and keeping it
     * would leave a live code readable in notification_db forever.
     */
    private static Map<String, Object> withoutOtp(Map<String, Object> payload) {
        if (payload == null || !payload.containsKey("otp")) return payload;
        Map<String, Object> redacted = new LinkedHashMap<>(payload);
        redacted.remove("otp");
        return redacted;
    }

    public record EmailQueued(UUID id) {}
}
