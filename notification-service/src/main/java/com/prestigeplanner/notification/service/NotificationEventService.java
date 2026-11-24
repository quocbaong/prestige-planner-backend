package com.prestigeplanner.notification.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.prestigeplanner.notification.dto.EmailRequest;
import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.dto.email.*;
import com.prestigeplanner.notification.entity.NotificationEntity;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Slf4j
@Service
public class NotificationEventService {
    private final InboxEventRepository inboxEvents;
    private final NotificationRepository notifications;
    private final EmailDeliveryService emails;
    private final OtpChallengeService otpChallenges;
    private final ObjectMapper objectMapper;
    private final UserDirectoryClient users;
    private final String frontendUrl;

    @Autowired
    public NotificationEventService(InboxEventRepository inboxEvents, NotificationRepository notifications,
                                    EmailDeliveryService emails, OtpChallengeService otpChallenges,
                                    ObjectMapper objectMapper, @Nullable UserDirectoryClient users,
                                    @Value("${prestigeplanner.notification.frontend-url:http://localhost:5173}") String frontendUrl) {
        this.inboxEvents = inboxEvents; this.notifications = notifications; this.emails = emails;
        this.otpChallenges = otpChallenges; this.objectMapper = objectMapper; this.users = users;
        this.frontendUrl = frontendUrl.replaceAll("/+$", "");
    }

    public NotificationEventService(InboxEventRepository inboxEvents, NotificationRepository notifications,
                                    EmailDeliveryService emails, OtpChallengeService otpChallenges,
                                    ObjectMapper objectMapper) {
        this(inboxEvents, notifications, emails, otpChallenges, objectMapper, null, "http://localhost:5173");
    }

    @Transactional
    public void accept(InternalEventRequest request) {
        if (request.getEventId() == null || request.getEventType() == null)
            throw new IllegalArgumentException("eventId and eventType are required");
        String correlation = request.getCorrelationId() == null ? request.getEventId().toString() : request.getCorrelationId();
        int inserted = inboxEvents.insertIfAbsent(request.getEventId(), request.getEventType(), correlation);
        if (inserted == 0) {
            inboxEvents.incrementDelivery(request.getEventId());
            log.info("duplicate notification event ignored eventId={}", request.getEventId());
            return;
        }
        Map<String, Object> payload = request.getPayload() == null ? Map.of() : request.getPayload();
        String type = request.getEventType().toLowerCase(Locale.ROOT);
        if (type.equals("registration.confirmed") || type.equals("registrationconfirmedevent")) registrationConfirmed(request.getEventId(), normalizeRegistration(payload));
        else if (type.equals("invitation.created")) invitationCreated(request.getEventId(), normalizeInvitation(payload));
        else if (type.equals("withdrawal.processed") || type.equals("withdrawalprocessedevent")) withdrawalProcessed(request.getEventId(), payload);
        else if (type.equals("auth.otp.requested")) authOtpRequested(request.getEventId(), payload);
        else if (type.equals("eventapproved") || type.equals("event.approved") || type.equals("eventapprovedevent")) eventApproved(request.getEventId(), payload);
        else if (type.equals("service.submitted") || type.equals("servicesubmitted")) serviceSubmitted(request.getEventId(), payload);
        else if (type.equals("service.approved") || type.equals("serviceapproved")) serviceApproved(request.getEventId(), payload);
        else if (type.equals("service.revision") || type.equals("servicerevision")) serviceRevision(request.getEventId(), payload);
        else if (type.equals("service.rejected") || type.equals("servicerejected")) serviceRejected(request.getEventId(), payload);
        else if (Set.of("upgrade.submitted", "upgrade.updated", "upgrade.withdrawn", "upgrade.approved", "upgrade.rejected",
                "role-revocation.submitted", "role-revocation.withdrawn", "role-revocation.approved", "role-revocation.rejected").contains(type))
            kycNotification(request.getEventId(), type, payload);
        else if (Set.of("booking.shortfall-requested", "booking.shortfall-reminder", "booking.shortfall-reminder.admin",
                "booking.completed", "booking.auto-accepted", "booking.work-accepted", "booking.disputed",
                "booking.expired", "booking.dispute-resolved", "booking.settled", "booking.deposit-forfeited",
                "booking.deposit-refund-pending", "booking.deposit-refunded").contains(type))
            bookingNotification(request.getEventId(), type, payload);
        else if (type.equals("direct.notification") || type.equals("notification.direct")) directNotification(request.getEventId(), payload);
        else if (type.equals("ticket.transferred") || type.equals("tickettransferred")) ticketTransferred(request.getEventId(), payload);
        else if (type.equals("ticket.revoked") || type.equals("ticketrevoked")) ticketRevoked(request.getEventId(), payload);
        else log.info("notification event accepted without side effect eventType={}", request.getEventType());
    }

    private void bookingNotification(UUID eventId, String type, Map<String, Object> p) {
        String bookingId = requiredBookingText(p, "bookingId");
        Map<String, Object> data = new LinkedHashMap<>(p);
        String context = " Đơn dịch vụ: " + bookingId + ".";
        Map<UUID, String> recipients = new LinkedHashMap<>();
        String title;
        switch (type) {
            case "booking.shortfall-requested", "booking.shortfall-reminder", "booking.shortfall-reminder.admin" -> {
                String amount = requiredBookingText(p, "shortfallAmount");
                title = type.equals("booking.shortfall-requested") ? "Cần thanh toán phần còn thiếu cho đơn dịch vụ"
                        : "Nhắc thanh toán phần còn thiếu cho đơn dịch vụ";
                String body = "Số tiền còn thiếu: " + amount + " VND." + context;
                if (type.endsWith(".admin")) addBookingAdmins(recipients, body);
                else addBookingRecipient(recipients, p, "organizerId", body + " Vui lòng thanh toán 'Phần còn thiếu' trong 'Đơn thuê của tôi'.");
            }
            case "booking.completed" -> {
                title = "Dịch vụ đã hoàn tất";
                String deadline = text(p, "acceptanceDeadline", "");
                addBookingRecipient(recipients, p, "organizerId", "Dịch vụ đã hoàn tất — vui lòng nghiệm thu hoặc khiếu nại" + (deadline.isBlank() ? "" : " trước " + deadline) + "." + context);
                addBookingRecipient(recipients, p, "vendorId", "Đơn dịch vụ đã hoàn tất, đang chờ nhà tổ chức nghiệm thu." + context);
            }
            case "booking.auto-accepted" -> {
                title = "Đơn dịch vụ đã được tự động nghiệm thu";
                String body = "Đơn dịch vụ đã được tự động nghiệm thu do quá hạn." + context;
                addBookingRecipient(recipients, p, "organizerId", body);
                addBookingRecipient(recipients, p, "vendorId", body);
            }
            case "booking.work-accepted" -> {
                title = "Đơn dịch vụ đã được nghiệm thu";
                addBookingRecipient(recipients, p, "vendorId", "Nhà tổ chức đã xác nhận nghiệm thu." + context);
            }
            case "booking.disputed" -> {
                title = "Đơn dịch vụ có khiếu nại";
                String body = "Nhà tổ chức đã khiếu nại đơn dịch vụ." + bookingDetail(p, "reason", " Lý do: ") + context;
                addBookingRecipient(recipients, p, "vendorId", body);
                addBookingAdmins(recipients, body);
            }
            case "booking.expired" -> {
                title = "Đơn dịch vụ đã hết hạn";
                String body = "Đơn dịch vụ đã hết hạn do chưa đặt cọc trước khi sự kiện bắt đầu." + context;
                addBookingRecipient(recipients, p, "organizerId", body);
                addBookingRecipient(recipients, p, "vendorId", body);
            }
            case "booking.dispute-resolved" -> {
                title = "Khiếu nại đã được xử lý";
                String resolution = switch (requiredBookingText(p, "outcome")) {
                    case "PAY_VENDOR" -> "Khiếu nại đã xử lý: thanh toán cho nhà cung cấp";
                    case "REFUND_ORGANIZER" -> "Khiếu nại đã xử lý: hoàn cọc cho nhà tổ chức";
                    default -> throw new IllegalArgumentException("Unknown booking dispute outcome");
                };
                String body = resolution + "." + bookingDetail(p, "note", " Ghi chú của quản trị viên: ") + context;
                addBookingRecipient(recipients, p, "organizerId", body);
                addBookingRecipient(recipients, p, "vendorId", body);
            }
            case "booking.settled" -> {
                title = "Đơn dịch vụ đã được quyết toán";
                String vendorAmount = text(p, "vendorAmount", text(p, "amount", ""));
                String organizerAmount = text(p, "organizerAmount", text(p, "amount", ""));
                String shortfall = decimal(p, "shortfallAmount", BigDecimal.ZERO).signum() > 0
                        ? " Phần còn thiếu: " + text(p, "shortfallAmount", "") + " VND." : "";
                addBookingRecipient(recipients, p, "vendorId", "Tiền đã được ghi có cho bạn" + (vendorAmount.isBlank() ? "" : ": " + vendorAmount + " VND") + "." + context);
                addBookingRecipient(recipients, p, "organizerId", "Tiền đã được lấy từ tiền vé" + (organizerAmount.isBlank() ? "" : ": " + organizerAmount + " VND") + "." + shortfall + context);
            }
            case "booking.deposit-forfeited" -> {
                title = "Tiền cọc đơn dịch vụ đã được xử lý";
                addBookingRecipient(recipients, p, "vendorId", "Tiền cọc đã được chuyển cho bạn do đơn bị huỷ." + context);
                addBookingRecipient(recipients, p, "organizerId", "Tiền cọc không được hoàn do đơn bị huỷ sau khi đặt cọc." + context);
            }
            case "booking.deposit-refund-pending" -> {
                title = "Tiền cọc đang chờ hoàn";
                addBookingRecipient(recipients, p, "organizerId", title + "." + context);
            }
            case "booking.deposit-refunded" -> {
                title = "Tiền cọc đã được hoàn";
                String amount = text(p, "amount", "");
                addBookingRecipient(recipients, p, "organizerId", title + (amount.isBlank() ? "" : ": " + amount + " VND")
                        + "." + bookingDetail(p, "note", " Ghi chú của quản trị viên: ") + context);
            }
            default -> throw new IllegalArgumentException("Unknown booking notification type");
        }
        String notificationType = type.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
        recipients.forEach((userId, body) -> saveKycNotification(eventId, userId, notificationType, title, body, data));
    }

    private static String requiredBookingText(Map<String, Object> p, String key) {
        String value = text(p, key, null);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Booking notification requires " + key);
        return value;
    }

    private static String bookingDetail(Map<String, Object> p, String key, String label) {
        String value = text(p, key, "");
        return value.isBlank() ? "" : label + value + ".";
    }

    private static void addBookingRecipient(Map<UUID, String> recipients, Map<String, Object> p, String key, String body) {
        UUID id = UUID.fromString(requiredBookingText(p, key));
        recipients.putIfAbsent(id, body);
    }

    private void addBookingAdmins(Map<UUID, String> recipients, String body) {
        for (var admin : users.recipients("ADMIN")) recipients.putIfAbsent(admin.id(), body);
    }

    private void kycNotification(UUID eventId, String eventType, Map<String, Object> p) {
        boolean upgrade = eventType.startsWith("upgrade.");
        String action = eventType.substring(eventType.indexOf('.') + 1);
        String status = switch (action) {
            case "submitted", "updated" -> "PENDING";
            case "withdrawn" -> "WITHDRAWN";
            case "approved" -> "APPROVED";
            case "rejected" -> "REJECTED";
            default -> throw new IllegalArgumentException("Unknown KYC action: " + action);
        };
        String notificationType = upgrade ? "UPGRADE_REQUEST" : "ROLE_REVOCATION";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("requestId", text(p, "requestId", ""));
        data.put("status", status);
        String note = text(p, "adminNote", "");
        String noteText = note.isBlank() ? "" : " Ghi chú: " + note;

        if (Boolean.TRUE.equals(p.get("notifyApplicant")) && !action.equals("updated") && !action.equals("withdrawn")) {
            String title = upgrade ? switch (action) {
                case "submitted" -> "Đã nhận hồ sơ nâng cấp";
                case "approved" -> "Hồ sơ nâng cấp đã được phê duyệt";
                default -> "Hồ sơ nâng cấp bị từ chối";
            } : switch (action) {
                case "submitted" -> "Đã nhận yêu cầu từ bỏ vai trò";
                case "approved" -> "Yêu cầu từ bỏ vai trò đã được phê duyệt";
                default -> "Yêu cầu từ bỏ vai trò bị từ chối";
            };
            String body = upgrade ? switch (action) {
                case "submitted" -> "Hồ sơ nâng cấp của bạn đã được tiếp nhận và đang chờ xét duyệt.";
                case "approved" -> "Hồ sơ nâng cấp của bạn đã được phê duyệt. Vui lòng đăng nhập lại để sử dụng vai trò mới.";
                default -> "Hồ sơ nâng cấp của bạn đã bị từ chối.";
            } : switch (action) {
                case "submitted" -> "Yêu cầu từ bỏ vai trò của bạn đã được tiếp nhận và đang chờ xét duyệt.";
                case "approved" -> "Yêu cầu từ bỏ vai trò của bạn đã được phê duyệt.";
                default -> "Yêu cầu từ bỏ vai trò của bạn đã bị từ chối.";
            };
            body += noteText;
            UUID userId = uuid(p, "userId");
            if (userId == null) throw new IllegalArgumentException("KYC notification requires userId");
            saveKycNotification(eventId, userId, notificationType, title, body, data);
            String email = text(p, "email", null);
            if (email == null || email.isBlank()) throw new IllegalArgumentException("KYC notification requires email");
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("fullName", text(p, "fullName", "bạn"));
            variables.put("role", text(p, "role", ""));
            variables.put("status", status);
            variables.put("title", title);
            variables.put("body", body);
            emails.queue(EmailRequest.builder().idempotencyKey(eventType + ":" + eventId).to(email)
                    .subject(title).template(upgrade ? "kyc-upgrade-result" : "role-revocation-result")
                    .variables(variables).build());
        }
        if (Boolean.TRUE.equals(p.get("notifyAdmins"))) {
            String title = upgrade ? switch (action) {
                case "submitted" -> "Có hồ sơ nâng cấp mới";
                case "updated" -> "Hồ sơ nâng cấp đã được cập nhật";
                case "withdrawn" -> "Hồ sơ nâng cấp đã bị rút";
                case "approved" -> "Hồ sơ nâng cấp đã được phê duyệt";
                default -> "Hồ sơ nâng cấp bị từ chối";
            } : switch (action) {
                case "submitted" -> "Có yêu cầu từ bỏ vai trò mới";
                case "withdrawn" -> "Yêu cầu từ bỏ vai trò đã được rút";
                case "approved" -> "Yêu cầu từ bỏ vai trò đã được phê duyệt";
                default -> "Yêu cầu từ bỏ vai trò bị từ chối";
            };
            String body = title + ": " + text(p, "fullName", "Người dùng") + ".";
            for (var admin : users.recipients("ADMIN")) {
                saveKycNotification(eventId, admin.id(), notificationType, title, body, data);
            }
        }
    }

    private void saveKycNotification(UUID eventId, UUID userId, String type, String title, String body, Map<String, Object> data) {
        notifications.save(NotificationEntity.builder().id(UUID.randomUUID()).userId(userId).type(type)
                .title(title).body(body).data(data).isRead(false).createdAt(Instant.now()).sourceEventId(eventId).build());
    }

    private void authOtpRequested(UUID eventId, Map<String, Object> p) {
        String email = text(p, "email", null);
        if (email == null) { log.warn("auth.otp.requested missing email eventId={}", eventId); return; }
        String otpType = text(p, "otpType", "registration");
        String generation = text(p, "generation", eventId.toString());
        long expiryMinutes = number(p, "expiryMinutes", 5).longValue();
        // The code is minted here rather than in auth-service: auth must never hold a live OTP.
        var otp = otpChallenges.mint(email, otpType, expiryMinutes);
        if (otp.isEmpty()) return;   // still inside the resend cooldown, so no mail is sent
        String subject = text(p, "subject", text(p, "title", "OTP verification"));
        OtpEmailPayload emailPayload = new OtpEmailPayload(text(p, "title", subject),
                text(p, "message", "Use the OTP below to continue."), otp.get(), expiryMinutes);
        emails.queue(EmailRequest.builder()
                .idempotencyKey("auth-otp:" + otpType + ":" + email.toLowerCase(Locale.ROOT) + ":" + generation)
                .to(email).subject(subject).template("otp-verification")
                .variables(asMap(emailPayload)).build());
    }

    private void registrationConfirmed(UUID eventId, Map<String, Object> p) {
        UUID attendeeId = uuid(p, "attendeeId"), registrationId = uuid(p, "registrationId");
        String eventTitle = text(p, "eventTitle", "Sự kiện");
        boolean isOnline = isOnlineEvent(p);
        Map<String, Object> data = new LinkedHashMap<>();
        String eventIdValue = text(p, "eventId", null);
        if (eventIdValue != null) data.put("eventId", eventIdValue);
        if (registrationId != null) data.put("registrationId", registrationId.toString());
        data.put("isOnline", isOnline);
        data.put("actionLabel", isOnline ? "VÀO PHÒNG CHỜ" : "CHI TIẾT VÉ");

        if (attendeeId != null) {
            String title = isOnline ? "Đăng ký vé trực tuyến thành công" : "Đăng ký vé thành công";
            String body = isOnline
                    ? "Chúc mừng! Bạn đã đăng ký thành công vé cho sự kiện trực tuyến '" + eventTitle + "'. Quyền tham dự phòng họp trực tuyến đã được cấp trong tài khoản của bạn."
                    : "Chúc mừng! Bạn đã đăng ký thành công vé cho sự kiện '" + eventTitle + "'. Vé điện tử và mã QR đã được tạo sẵn trong tài khoản của bạn.";

            notifications.save(NotificationEntity.builder().id(UUID.randomUUID()).userId(attendeeId)
                    .type("TICKET_CONFIRMED").title(title)
                    .body(body)
                    .data(data).isRead(false).createdAt(Instant.now()).sourceEventId(eventId).build());
        }

        UUID organizerId = uuid(p, "organizerId");
        if (organizerId != null) {
            String title = isOnline ? "Đăng ký vé trực tuyến mới" : "Đăng ký vé mới";
            String body = "Người dùng " + text(p, "attendeeName", text(p, "attendeeEmail", "Người dùng"))
                    + " vừa đăng ký thành công " + rawList(p, "tickets").size()
                    + (isOnline ? " vé trực tuyến cho sự kiện '" : " vé cho sự kiện '") + eventTitle + "'.";

            notifications.save(NotificationEntity.builder().id(UUID.randomUUID()).userId(organizerId)
                    .type("TICKET_CONFIRMED").title(title)
                    .body(body)
                    .data(data).isRead(false).createdAt(Instant.now()).sourceEventId(eventId).build());
        }

        String email = text(p, "attendeeEmail", null);
        if (email != null && registrationId != null) emails.queue(EmailRequest.builder()
                .idempotencyKey("registration-confirmed:" + registrationId).to(email)
                .subject("Xác nhận đăng ký sự kiện - " + eventTitle).template("ticket-confirmation")
                .variables(ticketVariables(p)).build());
    }

    private void withdrawalProcessed(UUID eventId, Map<String, Object> source) {
        Map<String, Object> p = normalizeWithdrawal(source);
        String email = text(p, "organizerEmail", null), requestId = text(p, "requestId", eventId.toString());
        boolean approved = "COMPLETED".equalsIgnoreCase(text(p, "status", ""));
        UUID organizerId = uuid(p, "organizerId");
        if (organizerId != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("withdrawalId", requestId);
            data.put("status", text(p, "status", ""));
            BigDecimal amount = decimal(p, "amount", BigDecimal.ZERO);
            data.put("amount", amount);
            notifications.save(NotificationEntity.builder().id(UUID.randomUUID()).userId(organizerId)
                    .type("WITHDRAWAL_UPDATE")
                    .title(approved ? "Yêu cầu rút tiền đã hoàn tất" : "Yêu cầu rút tiền bị từ chối")
                    .body(approved
                            ? "Yêu cầu rút " + amount.toPlainString() + " VND đã được xác nhận chuyển khoản."
                            : "Yêu cầu rút " + amount.toPlainString() + " VND đã bị từ chối. Vui lòng xem lịch sử rút tiền.")
                    .data(data).isRead(false).createdAt(Instant.now()).sourceEventId(eventId).build());
        }
        if (email == null) return;
        emails.queue(EmailRequest.builder()
                .idempotencyKey("withdrawal-processed:" + requestId).to(email)
                .subject(approved ? "Yêu cầu rút tiền đã được xử lý thành công" : "Yêu cầu rút tiền đã bị từ chối")
                .template("withdrawal-result").variables(withdrawalVariables(p)).build());
    }

    private void invitationCreated(UUID eventId, Map<String, Object> p) {
        String email = text(p, "inviteeEmail", null), token = text(p, "token", null);
        if (email == null || token == null) { log.warn("invitation.created missing invitee email or token eventId={}", eventId); return; }
        String invitationId = text(p, "invitationId", eventId.toString()), eventTitle = text(p, "eventTitle", "Sự kiện");
        InvitationEmailPayload emailPayload = new InvitationEmailPayload(eventTitle,
                text(p, "inviteLink", frontendUrl + "/invitations/" + token));
        emails.queue(EmailRequest.builder()
                .idempotencyKey("invitation-created:" + invitationId).to(email)
                .subject("Lời mời tham dự sự kiện: " + eventTitle).template("invitation")
                .variables(asMap(emailPayload)).build());
    }

    private void ticketTransferred(UUID eventId, Map<String, Object> p) {
        String recipientEmail = text(p, "recipientEmail", null);
        if (recipientEmail == null || recipientEmail.isBlank()) {
            log.warn("ticket.transferred missing recipientEmail eventId={}", eventId);
            return;
        }
        String ticketCode = text(p, "ticketCode", "");
        String senderName = text(p, "senderName", text(p, "buyerName", "Một người bạn"));
        String recipientName = text(p, "recipientName", "Bạn");
        String eventTitle = text(p, "eventTitle", "Sự kiện");
        String venue = text(p, "venue", "");
        String address = text(p, "address", "");
        String eventStartDate = text(p, "startDate", "");
        String seatNumber = text(p, "seatNumber", "");

        boolean isOnline = isOnlineEvent(p);
        boolean isOffline = !isOnline;

        String targetEventId = text(p, "eventId", eventId != null ? eventId.toString() : "");
        String waitingRoomUrl = targetEventId.isBlank()
                ? frontendUrl + "/attendee/tickets"
                : frontendUrl + "/events/" + targetEventId + "/room";

        String dynamicQrUrl = text(p, "dynamicQrUrl", null);
        if (dynamicQrUrl == null || dynamicQrUrl.isBlank()) {
            dynamicQrUrl = frontendUrl + "/tickets/guest-view"
                    + "?code=" + urlEncode(ticketCode)
                    + "&email=" + urlEncode(recipientEmail)
                    + "&name=" + urlEncode(recipientName)
                    + "&event=" + urlEncode(eventTitle)
                    + "&venue=" + urlEncode(venue)
                    + (seatNumber.isBlank() ? "" : "&seat=" + urlEncode(seatNumber))
                    + (isOnline ? "&online=true" : "")
                    + (!targetEventId.isBlank() ? "&eventId=" + urlEncode(targetEventId) : "");
        }

        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("senderName", senderName);
        vars.put("recipientName", recipientName);
        vars.put("recipientEmail", recipientEmail);
        vars.put("eventTitle", eventTitle);
        vars.put("venue", venue);
        vars.put("address", address);
        vars.put("startDate", eventStartDate);
        vars.put("ticketCode", ticketCode);
        vars.put("seatNumber", seatNumber);
        vars.put("dynamicQrUrl", dynamicQrUrl);
        vars.put("isOnline", isOnline);
        vars.put("isOffline", isOffline);
        vars.put("waitingRoomUrl", waitingRoomUrl);
        vars.put("eventId", targetEventId);

        String subject = isOnline
                ? "Bạn nhận được quyền tham dự sự kiện trực tuyến '" + eventTitle + "' từ " + senderName
                : "Bạn nhận được vé tham dự sự kiện '" + eventTitle + "' từ " + senderName;

        emails.queue(EmailRequest.builder()
                .idempotencyKey("ticket-transferred:" + ticketCode + ":" + recipientEmail)
                .to(recipientEmail)
                .subject(subject)
                .template("ticket-transfer")
                .variables(vars)
                .build());
    }

    private void ticketRevoked(UUID eventId, Map<String, Object> p) {
        String recipientEmail = text(p, "recipientEmail", "");
        if (recipientEmail == null || recipientEmail.isBlank()) {
            log.warn("ticket.revoked missing recipientEmail eventId={}", eventId);
            return;
        }
        String ticketCode = text(p, "ticketCode", "");
        String senderName = text(p, "senderName", "Người mua vé");
        String recipientName = text(p, "recipientName", "Bạn");
        String eventTitle = text(p, "eventTitle", "Sự kiện");
        String reason = text(p, "reason", "Chủ sở hữu đã thu hồi vé về tài khoản chính.");

        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("senderName", senderName);
        vars.put("recipientName", recipientName);
        vars.put("eventTitle", eventTitle);
        vars.put("ticketCode", ticketCode);
        vars.put("reason", reason);

        emails.queue(EmailRequest.builder()
                .idempotencyKey("ticket-revoked:" + ticketCode + ":" + recipientEmail + ":" + System.currentTimeMillis() / 1000)
                .to(recipientEmail)
                .subject("Thông báo: Vé tham dự sự kiện '" + eventTitle + "' đã được thu hồi")
                .template("ticket-revoked")
                .variables(vars)
                .build());
    }

    private void eventApproved(UUID eventId, Map<String, Object> p) {
        UUID eventIdVal = uuid(p, "eventId");
        UUID organizerId = uuid(p, "organizerId");
        String eventTitle = text(p, "title", text(p, "eventTitle", "Sự kiện của bạn"));

        Map<String, Object> data = new LinkedHashMap<>();
        if (eventIdVal != null) data.put("eventId", eventIdVal.toString());
        if (organizerId != null) data.put("organizerId", organizerId.toString());

        if (organizerId != null) {
            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(organizerId)
                    .type("EVENT_APPROVED")
                    .title("Sự kiện đã được phê duyệt")
                    .body("Chúc mừng! Sự kiện '" + eventTitle + "' của bạn đã được Admin phê duyệt thành công và đã sẵn sàng để mở bán vé.")
                    .data(data)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }

        String email = text(p, "organizerEmail", text(p, "email", null));
        String organizerName = text(p, "organizerName", text(p, "fullName", "Ban tổ chức"));

        if ((email == null || email.isBlank()) && users != null && organizerId != null) {
            try {
                var recipientOpt = users.findById(organizerId);
                if (recipientOpt.isPresent()) {
                    var r = recipientOpt.get();
                    if (r.email() != null && !r.email().isBlank()) {
                        email = r.email();
                    }
                    if (r.fullName() != null && !r.fullName().isBlank()) {
                        organizerName = r.fullName();
                    }
                }
            } catch (Exception ex) {
                log.warn("Cannot look up organizer profile for email notification eventId={}: {}", eventId, ex.getMessage());
            }
        }

        if (email != null && !email.isBlank()) {
            Map<String, Object> templateVars = new LinkedHashMap<>();
            templateVars.put("organizerName", organizerName);
            templateVars.put("eventTitle", eventTitle);
            templateVars.put("eventId", eventIdVal != null ? eventIdVal.toString() : eventId.toString());
            templateVars.put("dashboardUrl", frontendUrl + "/organizer/events");

            emails.queue(EmailRequest.builder()
                    .idempotencyKey("event-approved:" + eventId)
                    .to(email)
                    .subject("Sự kiện của bạn đã được phê duyệt - " + eventTitle)
                    .template("event-approved")
                    .variables(templateVars)
                    .build());
        }
    }

    private void serviceSubmitted(UUID eventId, Map<String, Object> p) {
        String serviceId = text(p, "serviceId", "");
        String serviceName = text(p, "serviceName", text(p, "name", "Gói dịch vụ mới"));
        String vendorName = text(p, "vendorName", "Đối tác Vendor");
        UUID vendorId = uuid(p, "vendorId");

        Map<String, Object> adminData = new LinkedHashMap<>();
        adminData.put("serviceId", serviceId);
        adminData.put("vendorName", vendorName);
        adminData.put("serviceName", serviceName);
        adminData.put("actionLabel", "KIỂM DUYỆT");

        // Gửi thông báo tới Ban Quản Trị Sàn (Admin)
        List<UUID> adminIds = List.of(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                UUID.fromString("85e0cbfd-8c28-4e05-9eb8-1752e675dd7e")
        );
        for (UUID adminId : adminIds) {
            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(adminId)
                    .type("SERVICE_SUBMITTED")
                    .title("Yêu cầu duyệt dịch vụ mới")
                    .body("Đối tác " + vendorName + " vừa gửi yêu cầu xét duyệt gói dịch vụ '" + serviceName + "'. Vui lòng kiểm tra và phê duyệt.")
                    .data(adminData)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }

        // Gửi thông báo xác nhận tới Vendor
        if (vendorId != null) {
            Map<String, Object> vendorData = new LinkedHashMap<>(adminData);
            vendorData.put("actionLabel", "XEM DỊCH VỤ");
            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(vendorId)
                    .type("SERVICE_SUBMITTED")
                    .title("Đã gửi hồ sơ duyệt dịch vụ")
                    .body("Gói dịch vụ '" + serviceName + "' đã được gửi tới Ban Quản Trị sàn Prestige Planner và đang chờ kiểm duyệt.")
                    .data(vendorData)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }
    }

    private void serviceApproved(UUID eventId, Map<String, Object> p) {
        String serviceId = text(p, "serviceId", "");
        String serviceName = text(p, "serviceName", text(p, "name", "Dịch vụ của bạn"));
        UUID vendorId = uuid(p, "vendorId");
        String adminNote = text(p, "adminNote", text(p, "note", ""));

        // Thông báo tới Vendor
        if (vendorId != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("serviceId", serviceId);
            data.put("serviceName", serviceName);
            data.put("status", "ACTIVE");
            data.put("actionLabel", "XEM DỊCH VỤ");
            if (!adminNote.isBlank()) data.put("adminNote", adminNote);

            String body = "Chúc mừng! Gói dịch vụ '" + serviceName + "' của bạn đã được Ban Quản Trị sàn phê duyệt và hiện đang hoạt động trên Sàn Dịch Vụ.";
            if (!adminNote.isBlank()) {
                body += " Ghi chú: " + adminNote;
            }

            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(vendorId)
                    .type("SERVICE_APPROVED")
                    .title("Gói dịch vụ đã được phê duyệt")
                    .body(body)
                    .data(data)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }

        // Thông báo tới Admin
        List<UUID> adminIds = List.of(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                UUID.fromString("85e0cbfd-8c28-4e05-9eb8-1752e675dd7e")
        );
        for (UUID adminId : adminIds) {
            Map<String, Object> adminData = new LinkedHashMap<>();
            adminData.put("serviceId", serviceId);
            adminData.put("actionLabel", "KIỂM DUYỆT");
            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(adminId)
                    .type("SERVICE_APPROVED")
                    .title("Đã phê duyệt gói dịch vụ")
                    .body("Gói dịch vụ '" + serviceName + "' (" + serviceId + ") đã được phê duyệt và kích hoạt trên Sàn.")
                    .data(adminData)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }
    }

    private void serviceRevision(UUID eventId, Map<String, Object> p) {
        String serviceId = text(p, "serviceId", "");
        String serviceName = text(p, "serviceName", text(p, "name", "Dịch vụ của bạn"));
        UUID vendorId = uuid(p, "vendorId");
        String reason = text(p, "reason", text(p, "adminNote", "Vui lòng cập nhật bổ sung thêm tài liệu và thông tin chi tiết."));

        // Thông báo tới Vendor
        if (vendorId != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("serviceId", serviceId);
            data.put("serviceName", serviceName);
            data.put("status", "REVISION");
            data.put("reason", reason);
            data.put("actionLabel", "BỔ SUNG THÔNG TIN");

            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(vendorId)
                    .type("SERVICE_REVISION")
                    .title("Yêu cầu bổ sung thông tin dịch vụ")
                    .body("Gói dịch vụ '" + serviceName + "' cần được chỉnh sửa/bổ sung thông tin. Lý do: " + reason)
                    .data(data)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }

        // Thông báo tới Admin
        List<UUID> adminIds = List.of(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                UUID.fromString("85e0cbfd-8c28-4e05-9eb8-1752e675dd7e")
        );
        for (UUID adminId : adminIds) {
            Map<String, Object> adminData = new LinkedHashMap<>();
            adminData.put("serviceId", serviceId);
            adminData.put("actionLabel", "KIỂM DUYỆT");
            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(adminId)
                    .type("SERVICE_REVISION")
                    .title("Đã gửi yêu cầu bổ sung thông tin")
                    .body("Đã gửi yêu cầu bổ sung cho gói dịch vụ '" + serviceName + "' (" + serviceId + "). Lý do: " + reason)
                    .data(adminData)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }
    }

    private void serviceRejected(UUID eventId, Map<String, Object> p) {
        String serviceId = text(p, "serviceId", "");
        String serviceName = text(p, "serviceName", text(p, "name", "Dịch vụ của bạn"));
        UUID vendorId = uuid(p, "vendorId");
        String reason = text(p, "reason", text(p, "adminNote", "Dịch vụ chưa đáp ứng tiêu chuẩn chất lượng của sàn."));

        // Thông báo tới Vendor
        if (vendorId != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("serviceId", serviceId);
            data.put("serviceName", serviceName);
            data.put("status", "REJECTED");
            data.put("reason", reason);
            data.put("actionLabel", "CHI TIẾT");

            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(vendorId)
                    .type("SERVICE_REJECTED")
                    .title("Gói dịch vụ không được phê duyệt")
                    .body("Gói dịch vụ '" + serviceName + "' đã bị từ chối kiểm duyệt. Lý do: " + reason)
                    .data(data)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }

        // Thông báo tới Admin
        List<UUID> adminIds = List.of(
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                UUID.fromString("85e0cbfd-8c28-4e05-9eb8-1752e675dd7e")
        );
        for (UUID adminId : adminIds) {
            Map<String, Object> adminData = new LinkedHashMap<>();
            adminData.put("serviceId", serviceId);
            adminData.put("actionLabel", "KIỂM DUYỆT");
            notifications.save(NotificationEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(adminId)
                    .type("SERVICE_REJECTED")
                    .title("Đã từ chối kiểm duyệt dịch vụ")
                    .body("Đã từ chối duyệt gói dịch vụ '" + serviceName + "' (" + serviceId + "). Lý do: " + reason)
                    .data(adminData)
                    .isRead(false)
                    .createdAt(Instant.now())
                    .sourceEventId(eventId)
                    .build());
        }
    }

    private void directNotification(UUID eventId, Map<String, Object> p) {
        UUID userId = uuid(p, "userId");
        if (userId == null) return;
        String notifType = text(p, "type", "SYSTEM");
        String title = text(p, "title", "Thông báo mới");
        String body = text(p, "body", "");
        Map<String, Object> data = map(p.get("data"));

        notifications.save(NotificationEntity.builder()
                .id(UUID.randomUUID())
                .userId(userId)
                .type(notifType)
                .title(title)
                .body(body)
                .data(data)
                .isRead(false)
                .createdAt(Instant.now())
                .sourceEventId(eventId)
                .build());
    }

    private static boolean isOnlineEvent(Map<String, Object> p) {
        String venue = text(p, "venue", "");
        String address = text(p, "address", "");
        String eventFormat = text(p, "eventFormat", text(p, "format", ""));
        Object isOnlineRaw = p.get("isOnline");
        if (isOnlineRaw == null && map(p.get("event")).containsKey("isOnline")) {
            isOnlineRaw = map(p.get("event")).get("isOnline");
        }
        return Boolean.parseBoolean(String.valueOf(isOnlineRaw))
                || "ONLINE".equalsIgnoreCase(eventFormat)
                || venue.toLowerCase(Locale.ROOT).contains("trực tuyến")
                || venue.toLowerCase(Locale.ROOT).contains("online")
                || address.toLowerCase(Locale.ROOT).contains("trực tuyến")
                || address.toLowerCase(Locale.ROOT).contains("online");
    }

    private Map<String, Object> ticketVariables(Map<String, Object> p) {
        String attendeeEmail = text(p, "attendeeEmail", "Người dùng"), organizerEmail = text(p, "organizerEmail", null);
        String attendeeName = text(p, "attendeeName", attendeeEmail);
        String eventTitle = text(p, "eventTitle", "Sự kiện");
        String venue = text(p, "venue", "");
        boolean isOnline = isOnlineEvent(p);
        boolean isOffline = !isOnline;

        List<TicketEmailItem> tickets = ticketItems(p, attendeeEmail, attendeeName, eventTitle, venue);
        String primaryDynamicQrUrl = tickets.isEmpty() || tickets.get(0).dynamicQrUrl() == null
                ? frontendUrl + "/attendee/tickets"
                : tickets.get(0).dynamicQrUrl();
        String viewTicketsUrl = frontendUrl + "/attendee/tickets";

        String eventId = text(p, "eventId", text(p, "event_id", ""));
        if (eventId.isBlank()) {
            Map<String, Object> eventMap = map(p.get("event"));
            if (!eventMap.isEmpty()) {
                eventId = text(eventMap, "id", text(eventMap, "eventId", ""));
            }
        }
        String waitingRoomUrl = eventId.isBlank()
                ? frontendUrl + "/attendee/tickets"
                : frontendUrl + "/events/" + eventId + "/room";

        TicketConfirmationEmailPayload payload = new TicketConfirmationEmailPayload(
                new AttendeeEmailSnapshot(attendeeName, attendeeEmail),
                new OrganizerEmailSnapshot(text(p, "organizerCompanyName", text(p, "organizerName", organizerEmail)), organizerEmail),
                new EventEmailSnapshot(eventTitle, instant(p.get("startDate")), venue, address),
                new RegistrationEmailSnapshot(text(p, "registrationId", ""), decimal(p, "finalAmount", BigDecimal.ZERO)), tickets);

        Map<String, Object> model = asMap(payload);
        model.put("eventId", eventId);
        model.put("waitingRoomUrl", waitingRoomUrl);
        model.put("isOffline", isOffline);
        model.put("isOnline", isOnline);
        model.put("primaryDynamicQrUrl", primaryDynamicQrUrl);
        model.put("viewTicketsUrl", viewTicketsUrl);
        return model;
    }

    private Map<String, Object> withdrawalVariables(Map<String, Object> p) {
        String organizerEmail = text(p, "organizerEmail", "Người dùng");
        WithdrawalEmailPayload payload = new WithdrawalEmailPayload(
                new OrganizerEmailSnapshot(text(p, "organizerCompanyName", text(p, "organizerName", organizerEmail)), organizerEmail),
                new WithdrawalRequestEmailSnapshot(text(p, "requestId", ""), decimal(p, "amount", BigDecimal.ZERO), text(p, "bankName", ""),
                        text(p, "bankAccount", ""), text(p, "accountOwner", ""), nullableText(p, "adminNote")), text(p, "status", ""));
        return asMap(payload);
    }

    private List<TicketEmailItem> ticketItems(Map<String, Object> p) {
        String attendeeEmail = text(p, "attendeeEmail", "Người dùng");
        String attendeeName = text(p, "attendeeName", attendeeEmail);
        String eventTitle = text(p, "eventTitle", "Sự kiện");
        String venue = text(p, "venue", "");
        return ticketItems(p, attendeeEmail, attendeeName, eventTitle, venue);
    }

    private List<TicketEmailItem> ticketItems(Map<String, Object> p, String attendeeEmail, String attendeeName, String eventTitle, String venue) {
        List<TicketEmailItem> result = new ArrayList<>();
        for (Object value : rawList(p, "tickets")) {
            Map<String, Object> ticket = map(value), type = map(ticket.get("ticketType"));
            String name = text(type, "name", text(ticket, "ticketTypeName", text(ticket, "typeName", "Vé tham dự")));
            BigDecimal price = decimal(type, "price", decimal(ticket, "ticketPrice", decimal(ticket, "price", BigDecimal.ZERO)));
            String ticketCode = text(ticket, "ticketCode", text(ticket, "code", ""));

            String dynamicQrUrl = frontendUrl + "/tickets/guest-view"
                    + "?code=" + urlEncode(ticketCode)
                    + "&email=" + urlEncode(attendeeEmail)
                    + "&name=" + urlEncode(attendeeName)
                    + "&event=" + urlEncode(eventTitle)
                    + "&venue=" + urlEncode(venue);

            result.add(new TicketEmailItem(ticketCode, new TicketTypeSnapshot(name, price), dynamicQrUrl));
        }
        return result;
    }

    private static String urlEncode(String val) {
        if (val == null) return "";
        try {
            return URLEncoder.encode(val, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return val;
        }
    }

    private Map<String, Object> asMap(Object value) {
        ObjectMapper mapper = objectMapper == null
                ? new ObjectMapper().registerModule(new JavaTimeModule())
                : objectMapper;
        return mapper.convertValue(value, new TypeReference<>() { });
    }

    private static String text(Map<String, Object> p, String key, String fallback) {
        Object value = p.get(key); return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }
    private static String nullableText(Map<String, Object> p, String key) {
        Object value = p.get(key); return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value);
    }
    private static Map<String, Object> normalizeRegistration(Map<String, Object> source) {
        Map<String, Object> p = new LinkedHashMap<>(source), attendee = map(source.get("attendee")), organizer = map(source.get("organizer")), event = map(source.get("event"));
        if (!attendee.isEmpty()) { p.putIfAbsent("attendeeId", attendee.get("id")); p.putIfAbsent("attendeeEmail", attendee.get("email")); p.putIfAbsent("attendeeName", attendee.get("displayName")); }
        if (!organizer.isEmpty()) { p.putIfAbsent("organizerId", organizer.get("id")); p.putIfAbsent("organizerEmail", organizer.get("email")); p.putIfAbsent("organizerCompanyName", organizer.get("companyName")); }
        if (!event.isEmpty()) {
            p.putIfAbsent("eventId", event.get("id"));
            p.putIfAbsent("eventTitle", event.get("title"));
            p.putIfAbsent("startDate", event.get("startDate"));
            p.putIfAbsent("venue", event.get("venue"));
            p.putIfAbsent("address", event.get("address"));
            p.putIfAbsent("format", event.get("format"));
            p.putIfAbsent("eventFormat", event.get("eventFormat"));
            if (event.containsKey("isOnline")) p.putIfAbsent("isOnline", event.get("isOnline"));
        }
        return p;
    }
    private static Map<String, Object> normalizeWithdrawal(Map<String, Object> source) {
        Map<String, Object> p = new LinkedHashMap<>(source), organizer = map(source.get("organizer")), request = map(source.get("request"));
        if (!organizer.isEmpty()) { p.putIfAbsent("organizerId", organizer.get("id")); p.putIfAbsent("organizerEmail", organizer.get("email")); p.putIfAbsent("organizerCompanyName", organizer.get("companyName")); }
        if (!request.isEmpty()) { p.putIfAbsent("requestId", request.get("id")); p.putIfAbsent("amount", request.get("amount")); p.putIfAbsent("bankName", request.get("bankName")); p.putIfAbsent("bankAccount", request.get("bankAccount")); p.putIfAbsent("accountOwner", request.get("accountOwner")); p.putIfAbsent("adminNote", request.get("adminNote")); }
        return p;
    }
    private static Map<String, Object> normalizeInvitation(Map<String, Object> source) {
        Map<String, Object> p = new LinkedHashMap<>(source), invitee = map(source.get("invitee")), event = map(source.get("event"));
        if (!invitee.isEmpty()) p.putIfAbsent("inviteeEmail", invitee.get("email")); if (!event.isEmpty()) p.putIfAbsent("eventTitle", event.get("title")); return p;
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> map(Object value) { return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of(); }
    private static UUID uuid(Map<String, Object> p, String key) {
        String val = text(p, key, null);
        if (val == null) return null;
        if ("VND-001".equalsIgnoreCase(val)) return UUID.fromString("44444444-4444-4444-4444-444444444444");
        try { return UUID.fromString(val); } catch (Exception ignored) { return null; }
    }
    private static Number number(Map<String, Object> p, String key, Number fallback) { Object value = p.get(key); if (value instanceof Number n) return n; try { return new BigDecimal(String.valueOf(value)); } catch (Exception ignored) { return fallback; } }
    private static BigDecimal decimal(Map<String, Object> p, String key, BigDecimal fallback) { Number value = number(p, key, fallback); return value instanceof BigDecimal d ? d : new BigDecimal(value.toString()); }
    private static Instant instant(Object value) { if (value instanceof Instant i) return i; if (value == null || String.valueOf(value).isBlank()) return null; try { return Instant.parse(String.valueOf(value)); } catch (Exception ignored) { return null; } }
    private static List<?> rawList(Map<String, Object> p, String key) { Object value = p.get(key); return value instanceof List<?> list ? list : List.of(); }
}
