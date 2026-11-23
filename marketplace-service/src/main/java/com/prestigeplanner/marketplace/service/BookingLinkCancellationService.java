package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.client.PaymentClient;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BookingLinkCancellationService {
    private static final Logger log = LoggerFactory.getLogger(BookingLinkCancellationService.class);
    private final ServiceBookingRepository bookings;
    private final PaymentClient payments;
    private final TransactionTemplate transactions;

    public BookingLinkCancellationService(ServiceBookingRepository bookings, PaymentClient payments, PlatformTransactionManager manager) {
        this.bookings = bookings;
        this.payments = payments;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void reserveDepositId(ServiceBooking booking) {
        if ("ACCEPTED".equals(booking.getStatus()) && booking.getDepositPaidAt() == null && booking.getDepositPaymentId() == null) {
            String id = BookingPaymentService.paymentId(booking.getId(), "DEPOSIT");
            if (bookings.reserveCancellationDepositId(booking.getId(), id) == 1) booking.setDepositPaymentId(id);
        }
    }

    public void afterCommit(ServiceBooking booking) {
        String id = booking.getId();
        String deposit = booking.getDepositPaidAt() == null ? booking.getDepositPaymentId() : null;
        String shortfall = booking.getShortfallPaidAt() == null ? booking.getShortfallPaymentId() : null;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                cancel(id, deposit, true);
                cancel(id, shortfall, false);
            }
        });
    }

    @Scheduled(fixedDelayString = "${prestigeplanner.marketplace.booking-completion-delay-ms:60000}")
    public void retry() {
        var pending = transactions.execute(status -> bookings.cancelledWithOpenLinks());
        if (pending == null) return;
        for (ServiceBooking booking : pending) {
            if (booking.getDepositPaidAt() == null && !Boolean.TRUE.equals(booking.getDepositLinkCancelled()))
                cancel(booking.getId(), booking.getDepositPaymentId(), true);
            if (booking.getShortfallPaidAt() == null && !Boolean.TRUE.equals(booking.getShortfallLinkCancelled()))
                cancel(booking.getId(), booking.getShortfallPaymentId(), false);
        }
    }

    private void cancel(String bookingId, String paymentId, boolean deposit) {
        if (paymentId == null || paymentId.isBlank()) return;
        try {
            String result = payments.cancel(paymentId);
            if (!java.util.Set.of("CANCELLED", "NO_PAYMENT", "PAID").contains(result)) {
                log.warn("Không thể hủy liên kết thanh toán {}: {}", paymentId, result);
                return;
            }
            transactions.executeWithoutResult(status -> {
                if (deposit) bookings.markDepositLinkCancelled(bookingId, paymentId);
                else bookings.markShortfallLinkCancelled(bookingId, paymentId);
            });
        } catch (RuntimeException ex) {
            log.warn("Không thể hủy liên kết thanh toán {}", paymentId, ex);
        }
    }
}
