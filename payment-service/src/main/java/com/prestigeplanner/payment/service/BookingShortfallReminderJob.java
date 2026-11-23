package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.repository.BookingSettlementRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class BookingShortfallReminderJob {
    private static final Logger log = LoggerFactory.getLogger(BookingShortfallReminderJob.class);
    private final BookingSettlementRepository settlements;
    private final BookingAdminFinanceService service;
    public BookingShortfallReminderJob(BookingSettlementRepository settlements, BookingAdminFinanceService service) {
        this.settlements=settlements; this.service=service;
    }
    @Scheduled(fixedDelayString = "${prestigeplanner.payment.booking-reminder-delay-ms:60000}",
            initialDelayString = "${prestigeplanner.payment.booking-reminder-initial-delay-ms:60000}")
    public void remind() {
        for (String id : settlements.findDueReminders()) {
            try { service.remind(id); }
            catch (RuntimeException ex) { log.warn("Không thể nhắc khoản thiếu {}, sẽ thử lại", id, ex); }
        }
    }
}
