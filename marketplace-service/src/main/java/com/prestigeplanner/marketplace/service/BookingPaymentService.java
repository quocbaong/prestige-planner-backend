package com.prestigeplanner.marketplace.service;

import com.prestigeplanner.marketplace.client.PaymentClient;
import com.prestigeplanner.marketplace.dto.response.BookingPaymentResponse;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

@Service
public class BookingPaymentService {
    private final ServiceBookingRepository bookings;
    private final PaymentClient payments;

    public BookingPaymentService(ServiceBookingRepository bookings, PaymentClient payments) {
        this.bookings = bookings;
        this.payments = payments;
    }

    public static String paymentId(String bookingId, String kind) {
        String prefix = "DEPOSIT".equals(kind) ? "booking-deposit:" : "booking-shortfall:";
        return UUID.nameUUIDFromBytes((prefix + bookingId).getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Transactional
    public BookingPaymentResponse deposit(String id, Jwt jwt) {
        ServiceBooking booking = payable(id, jwt);
        if (!"ACCEPTED".equals(booking.getStatus()) || booking.getDepositPaidAt() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Đơn dịch vụ không ở trạng thái chờ thanh toán cọc");
        }
        if (booking.getSurveyStatus() != null
                && !"CONFIRMED".equals(booking.getSurveyStatus())
                && !"SKIPPED".equals(booking.getSurveyStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cần hoàn tất xác nhận Phiếu khảo sát mặt bằng & kỹ thuật trước khi thanh toán cọc");
        }
        if (booking.getContractStatus() != null && !"SIGNED".equals(booking.getContractStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Hai bên cần ký xác nhận Hợp đồng điện tử trước khi thanh toán cọc");
        }
        return authorize(booking, booking.getDepositAmount(), "DEPOSIT");
    }

    @Transactional
    public BookingPaymentResponse shortfall(String id, Jwt jwt) {
        ServiceBooking booking = payable(id, jwt);
        if (booking.getShortfallAmount() == null || booking.getShortfallAmount() <= 0 || booking.getShortfallPaidAt() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Đơn dịch vụ không có phần còn thiếu chưa thanh toán");
        }
        return authorize(booking, booking.getShortfallAmount(), "SHORTFALL");
    }

    @Transactional(readOnly = true)
    public ServiceBooking get(String id, Jwt jwt) {
        ServiceBooking booking = bookings.findById(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn dịch vụ"));
        String role = jwt.getClaimAsString("role");
        String userId = jwt.getClaimAsString("userId");
        if (!("ADMIN".equals(role) || "ROLE_ADMIN".equals(role)
                || ("ORGANIZER".equals(role) && userId != null && userId.equals(booking.getOrganizerId()))
                || ("VENDOR".equals(role) && userId != null && userId.equals(booking.getVendorId())))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bạn không có quyền xem đơn dịch vụ này");
        }
        return booking;
    }

    private ServiceBooking payable(String id, Jwt jwt) {
        ServiceBooking booking = bookings.findForUpdate(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đơn dịch vụ"));
        String userId = jwt.getClaimAsString("userId");
        if (!"ORGANIZER".equals(jwt.getClaimAsString("role")) || userId == null
                || !Objects.equals(userId, booking.getOrganizerId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ nhà tổ chức sở hữu đơn dịch vụ được thanh toán");
        }
        return booking;
    }

    private BookingPaymentResponse authorize(ServiceBooking booking, Long amount, String kind) {
        if (amount == null || amount <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Số tiền thanh toán không hợp lệ");
        }
        String id = paymentId(booking.getId(), kind);
        if ("DEPOSIT".equals(kind)) booking.setDepositPaymentId(id);
        else booking.setShortfallPaymentId(id);
        bookings.saveAndFlush(booking);
        var response = payments.authorize(booking, id, amount, kind);
        return new BookingPaymentResponse(booking.getId(), id, response.paymentUrl(), amount, response.status(),
                response.qrCode(), response.accountNumber(), response.accountName(), response.bin(),
                response.description(), response.orderCode(), response.expiredAt());
    }
}
