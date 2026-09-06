package com.prestigeplanner.order.service;

import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.repository.RegistrationRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Releases inventory held by checkouts that were abandoned or lost mid-fulfillment. */
@Component
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class PendingRegistrationCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(PendingRegistrationCleanupJob.class);

    private final RegistrationRepository registrations;
    private final OrderApplicationService orders;
    private final long ttlMinutes;

    public PendingRegistrationCleanupJob(
            RegistrationRepository registrations,
            OrderApplicationService orders,
            @Value("${prestigeplanner.order.pending-registration-ttl-minutes:30}") long ttlMinutes) {
        this.registrations = registrations;
        this.orders = orders;
        this.ttlMinutes = Math.max(1, ttlMinutes);
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.order.pending-cleanup-delay-ms:60000}")
    public void releaseExpired() {
        Instant cutoff = Instant.now().minus(ttlMinutes, ChronoUnit.MINUTES);
        for (Registration registration : registrations.findByStatusAndCreatedAtBefore("PENDING", cutoff)) {
            try {
                orders.cancel(registration.getEventId(), registration.getId(), null);
            } catch (RuntimeException failure) {
                // Keep it PENDING so the next scheduled pass can retry a temporary
                // ticket-service/network failure. Confirmed orders are never selected.
                log.warn("Could not release abandoned registration {}", registration.getId(), failure);
            }
        }
    }
}
