package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.dto.EmailRequest;
import com.prestigeplanner.notification.dto.InternalEventRequest;
import com.prestigeplanner.notification.repository.InboxEventRepository;
import com.prestigeplanner.notification.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import com.prestigeplanner.notification.config.ThymeleafTemporalDialect;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class EmailTemplateRenderingIntegrationTest {
    private EmailTemplateService templates;

    @BeforeEach
    void setUp() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        resolver.setCacheable(false);

        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.addDialect(new ThymeleafTemporalDialect());
        templates = new EmailTemplateService(engine);
    }

    @Test
    void ticketEmailsUseSafeLinksAndOmitMissingTransferLink() {
        InboxEventRepository inbox = mock(InboxEventRepository.class);
        EmailDeliveryService emails = mock(EmailDeliveryService.class);
        when(inbox.insertIfAbsent(any(), anyString(), anyString())).thenReturn(1);
        NotificationEventService service = new NotificationEventService(inbox, mock(NotificationRepository.class),
                emails, mock(OtpChallengeService.class), null, null, "https://app.test");

        service.accept(InternalEventRequest.builder().eventId(UUID.randomUUID()).eventType("registration.confirmed")
                .payload(Map.of("registrationId", UUID.randomUUID().toString(), "attendeeEmail", "buyer@example.test",
                        "tickets", List.of(Map.of("ticketCode", "ABC")))).build());
        String magicLink = "https://app.test/tickets/guest-view?t=PPL1.example";
        service.accept(InternalEventRequest.builder().eventId(UUID.randomUUID()).eventType("ticket.transferred")
                .payload(Map.of("recipientEmail", "recipient@example.test", "ticketCode", "ABC", "dynamicQrUrl", magicLink)).build());
        service.accept(InternalEventRequest.builder().eventId(UUID.randomUUID()).eventType("ticket.transferred")
                .payload(Map.of("recipientEmail", "recipient@example.test", "ticketCode", "DEF")).build());

        ArgumentCaptor<EmailRequest> captured = ArgumentCaptor.forClass(EmailRequest.class);
        verify(emails, times(3)).queue(captured.capture());
        List<EmailRequest> requests = captured.getAllValues();
        String purchase = templates.render(requests.get(0).getTemplate(), requests.get(0).getVariables());
        String transfer = templates.render(requests.get(1).getTemplate(), requests.get(1).getVariables());
        String missing = templates.render(requests.get(2).getTemplate(), requests.get(2).getVariables());
        assertThat(purchase).contains("https://app.test/attendee/tickets").doesNotContain("guest-view?code=", "&amp;email=");
        assertThat(transfer).contains(magicLink).doesNotContain("guest-view?code=", "email=");
        assertThat(missing).doesNotContain("guest-view", "M? V? &amp; Xem M? QR");
    }

    @Test
    void rendersVerificationTemplateWithRealThymeleafEngine() {
        String html = templates.render("verification", Map.of("displayName", "Alice", "verificationUrl", "https://app.test/verify/abc"));

        assertThat(html).contains("Alice", "https://app.test/verify/abc");
    }

    @Test
    void rendersOtpTemplateWithRealThymeleafEngine() {
        String html = templates.render("otp-verification", Map.of("title", "Verify account", "message", "Enter this code", "otp", "123456", "expiryMinutes", 5));

        assertThat(html).contains("Verify account", "Enter this code", "123456", ">5<");
    }

    @Test
    void rendersInvitationTemplateWithRealThymeleafEngine() {
        String html = templates.render("invitation", Map.of("eventTitle", "Launch event", "inviteLink", "https://app.test/invitations/token"));

        assertThat(html).contains("Launch event", "https://app.test/invitations/token");
    }

    @Test
    void rendersTicketConfirmationWithNestedTicketDtoShapeAndTemporalValue() {
        Map<String, Object> ticket = Map.of("ticketCode", "ABC", "dynamicQrUrl", "https://app.test/attendee/tickets", "ticketType", Map.of("name", "VIP", "price", new BigDecimal("100000")));
        Map<String, Object> variables = Map.of(
                "isOffline", true,
                "isOnline", false,
                "attendee", Map.of("displayName", "Alice", "email", "alice@example.test"),
                "organizer", Map.of("companyName", "Acme Events", "email", "organizer@example.test"),
                "event", Map.of("title", "Launch event", "startDate", Instant.parse("2026-08-26T10:15:00Z"), "venue", "Hall A", "address", "Bangkok"),
                "registration", Map.of("id", "registration-1", "finalAmount", new BigDecimal("100000")),
                "tickets", List.of(ticket));

        String html = templates.render("ticket-confirmation", variables);

        assertThat(html).contains("Alice", "Acme Events", "Launch event", "26/08/2026 17:15", "ABC", "VIP", "100,000", "registration-1");
    }

    @Test
    void rendersTicketConfirmationForOnlineEventWithZeroDirectLink() {
        Map<String, Object> ticket = Map.of("ticketCode", "ONLINE-ABC", "ticketType", Map.of("name", "Standard", "price", new BigDecimal("50000")));
        Map<String, Object> variables = Map.of(
                "isOnline", true,
                "isOffline", false,
                "eventId", "11111111-2222-3333-4444-555555555555",
                "waitingRoomUrl", "https://prestigeplanner.id.vn/events/11111111-2222-3333-4444-555555555555/room",
                "attendee", Map.of("displayName", "Bob", "email", "bob@example.test"),
                "organizer", Map.of("companyName", "Webinar Corp", "email", "organizer@example.test"),
                "event", Map.of("title", "Tech Webinar 2026", "startDate", Instant.parse("2026-08-26T10:15:00Z"), "venue", "Trực tuyến qua Zoom", "address", "Trực tuyến"),
                "registration", Map.of("id", "registration-online-1", "finalAmount", new BigDecimal("50000")),
                "tickets", List.of(ticket));

        String html = templates.render("ticket-confirmation", variables);

        assertThat(html).contains("PH&Ograve;NG CHỜ SỰ KIỆN TRỰC TUYẾN",
                "V&Agrave;O PH&Ograve;NG CHỜ SỰ KIỆN",
                "https://prestigeplanner.id.vn/events/11111111-2222-3333-4444-555555555555/room",
                "Phòng chờ")
                .doesNotContain("zoom.us", "passcode", "password=");
    }

    @Test
    void rendersWithdrawalTemplateAndOmitsNullAdminNote() {
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("id", "withdrawal-1");
        request.put("amount", new BigDecimal("250000"));
        request.put("bankName", "Bank");
        request.put("bankAccount", "123");
        request.put("accountOwner", "Acme");
        request.put("adminNote", null);
        Map<String, Object> variables = Map.of(
                "organizer", Map.of("companyName", "Acme Events", "email", "organizer@example.test"),
                "request", request, "status", "COMPLETED");

        String html = templates.render("withdrawal-result", variables);

        assertThat(html).contains("Acme Events", "withdrawal-1", "250,000", "Bank", "123").doesNotContain("adminNote");
    }

    @Test
    void rendersRawHtmlTemplateWithoutEscapingBody() {
        String html = templates.render("raw-html", Map.of("body", "<h1>Raw content</h1>"));

        assertThat(html).contains("<h1>Raw content</h1>");
    }
    @Test
    void rendersKycTemplatesWithEscapedVietnameseContent() {
        for (String template : List.of("kyc-upgrade-result", "role-revocation-result")) {
            for (String status : List.of("PENDING", "APPROVED", "REJECTED")) {
                String html = templates.render(template, Map.of("fullName", "Nguyễn An", "title", "Kết quả hồ sơ", "status", status,
                        "body", "Vui lòng đăng nhập lại để sử dụng vai trò mới. Ghi chú: <b>Thiếu giấy tờ</b>"));
                String expected = switch (status) {
                    case "PENDING" -> "đang chờ xét duyệt";
                    case "APPROVED" -> "đã được phê duyệt";
                    default -> "đã bị từ chối";
                };
                assertThat(html).contains("Nguyễn An", "Kết quả hồ sơ", "Vui lòng đăng nhập lại để sử dụng vai trò mới",
                                "&lt;b&gt;Thiếu giấy tờ&lt;/b&gt;", expected, "Trân trọng")
                        .doesNotContain("<b>Thiếu giấy tờ</b>");
            }
        }
    }
}
