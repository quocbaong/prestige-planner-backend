package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.repository.EscrowHoldRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class BookingSettlementJob {
    private static final Logger log = LoggerFactory.getLogger(BookingSettlementJob.class);
    private final EscrowHoldRepository holds;
    private final BookingSettlementService settlement;
    public BookingSettlementJob(EscrowHoldRepository holds, BookingSettlementService settlement) {
        this.holds = holds; this.settlement = settlement;
    }
    @Scheduled(fixedDelayString = "${prestigeplanner.payment.booking-settlement-delay-ms:60000}",
            initialDelayString = "${prestigeplanner.payment.booking-settlement-initial-delay-ms:60000}")
    public void settleBookings() {
        for (EscrowHold hold : holds.findHeldBookingDeposits()) {
            try { settlement.settle(hold.getBookingId()); }
            catch (RuntimeException ex) { log.warn("Booking settlement will be retried: {}", hold.getBookingId(), ex); }
        }
    }
}
