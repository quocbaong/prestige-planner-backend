package com.prestigeplanner.order.contract;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.controller.OrderReportController;
import com.prestigeplanner.order.controller.OrganizerRegistrationController;
import com.prestigeplanner.order.controller.RefundAdminController;
import com.prestigeplanner.order.controller.RegistrationController;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.*;
import com.prestigeplanner.order.service.impl.OrderReportServiceImpl;
import com.prestigeplanner.order.service.impl.OrganizerRegistrationServiceImpl;
import com.prestigeplanner.order.service.impl.RegistrationServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class OrderHttpContractTest {
    private MockMvc mvc;
    private OrderApplicationService service;
    private RefundAdminService refundAdminService;
    private UUID eventId;
    private UUID registrationId;
    private UUID attendeeId;
    private RegistrationDetailResponse detail;
    private Authentication attendee;
    private Authentication organizer;
    private UUID organizerId;

    @BeforeEach
    void setUp() {
        service = mock(OrderApplicationService.class);
        refundAdminService = mock(RefundAdminService.class);
        eventId = UUID.randomUUID();
        registrationId = UUID.randomUUID();
        attendeeId = UUID.randomUUID();
        organizerId = UUID.randomUUID();
        attendee =
                new JwtAuthenticationToken(
                        Jwt.withTokenValue("attendee-token")
                                .header("alg", "none")
                                .subject("alice@example.com")
                                .claim("userId", attendeeId.toString())
                                .claim("role", "ATTENDEE")
                                .claim("fullName", "Alice")
                                .claim("email", "alice@example.com")
                                .build());
        organizer =
                new JwtAuthenticationToken(
                        Jwt.withTokenValue("organizer-token")
                                .header("alg", "none")
                                .subject("organizer@example.com")
                                .claim("userId", organizerId.toString())
                                .claim("role", "ORGANIZER")
                                .build());
        Instant now = Instant.parse("2026-08-21T10:15:30Z");
        OrderTicketItemResponse item =
                new OrderTicketItemResponse(
                        UUID.randomUUID(),
                        "TKT-ABCD1234",
                        "VIP",
                        new BigDecimal("125.50"),
                        "ACTIVE",
                        "QR-token",
                        "https://res.cloudinary.com/test/image/upload/prestigeplanner/qrcodes/static.png",
                        Instant.parse("2026-08-21T11:00:00Z"));
        detail =
                new RegistrationDetailResponse(
                        registrationId,
                        eventId,
                        "Launch event",
                        now,
                        now.plusSeconds(3600),
                        "Main hall",
                        "TECH",
                        "https://cdn.example/banner.png",
                        attendeeId,
                        "Alice",
                        "alice@example.com",
                        "PENDING",
                        new BigDecimal("125.50"),
                        BigDecimal.ZERO,
                        new BigDecimal("125.50"),
                        null,
                        "note",
                        null,
                        null,
                        now,
                        List.of(item),
                        "https://pay.payos.vn/web/"
                                + registrationId,
                        "launch-event");
        mvc =
                MockMvcBuilders.standaloneSetup(
                                new RegistrationController(new RegistrationServiceImpl(service)),
                                new OrganizerRegistrationController(
                                        new OrganizerRegistrationServiceImpl(service)),
                                new OrderReportController(new OrderReportServiceImpl(service)),
                                new RefundAdminController(refundAdminService))
                        .setMessageConverters(
                                new MappingJackson2HttpMessageConverter(objectMapper()))
                        .defaultRequest(get("/").principal(attendee))
                        .build();
    }

    @Test
    void registerAndConfirmKeepLegacyDetailShapeAndStatuses() throws Exception {
        when(service.register(
                        any(UUID.class),
                        any(UUID.class),
                        nullable(String.class),
                        nullable(String.class),
                        any(RegisterEventRequest.class)))
                .thenReturn(detail);
        when(service.confirm(eventId, registrationId, attendeeId)).thenReturn(detail);
        when(service.cancel(eventId, registrationId, attendeeId)).thenReturn(detail);
        String body =
                """
                {"tickets":[{"ticketTypeId":"%s","quantity":1}],
                 "couponCode":"EARLY","notes":"note"}
                """
                        .formatted(UUID.randomUUID());

        mvc.perform(
                        post("/api/v1/events/{eventId}/registrations/register", eventId)
                                .principal(attendee)
                                .header("X-User-Id", attendeeId)
                                .header("X-User-Name", "Alice")
                                .header("X-User-Email", "alice@example.com")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(registrationId.toString()))
                .andExpect(jsonPath("$.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.eventSlug").value("launch-event"))
                .andExpect(jsonPath("$.attendeeId").value(attendeeId.toString()))
                .andExpect(jsonPath("$.attendeeName").value("Alice"))
                .andExpect(jsonPath("$.attendeeEmail").value("alice@example.com"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.totalAmount").value(125.50))
                .andExpect(jsonPath("$.tickets[0].ticketCode").value("TKT-ABCD1234"))
                .andExpect(jsonPath("$.tickets[0].qrCodeToken").value("QR-token"))
                .andExpect(jsonPath("$.tickets[0].checkedInAt").value("2026-08-21T11:00:00Z"))
                .andExpect(
                        jsonPath("$.paymentUrl")
                                .value(
                                        "https://pay.payos.vn/web/"
                                                + registrationId));

        mvc.perform(
                        post(
                                        "/api/v1/events/{eventId}/registrations/{registrationId}/confirm",
                                        eventId,
                                        registrationId)
                                .principal(attendee))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(registrationId.toString()))
                .andExpect(
                        jsonPath("$.tickets[0].qrImageUrl")
                                .value(
                                        "https://res.cloudinary.com/test/image/upload/prestigeplanner/qrcodes/static.png"));

        mvc.perform(
                        post(
                                        "/api/v1/events/{eventId}/registrations/{registrationId}/cancel",
                                        eventId,
                                        registrationId)
                                .principal(attendee))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(registrationId.toString()));
    }

    @Test
    void attendeeAndOrganizerReadsKeepListAndDetailResponseTypes() throws Exception {
        RegistrationResponse summary =
                new RegistrationResponse(
                        registrationId,
                        eventId,
                        "Launch event",
                        attendeeId,
                        "Alice",
                        "alice@example.com",
                        "CONFIRMED",
                        new BigDecimal("125.50"),
                        new BigDecimal("125.50"),
                        Instant.parse("2026-08-21T10:15:30Z"));
        when(service.mine(attendeeId)).thenReturn(List.of(detail));
        when(service.mineDetail(registrationId, attendeeId)).thenReturn(detail);
        when(service.eventRegistrations(eventId, organizerId)).thenReturn(List.of(summary));
        when(service.eventDetail(eventId, registrationId, organizerId)).thenReturn(detail);

        mvc.perform(get("/api/v1/attendee/registrations").header("X-User-Id", attendeeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(registrationId.toString()))
                .andExpect(jsonPath("$[0].tickets[0].status").value("ACTIVE"));
        mvc.perform(
                        get("/api/v1/attendee/registrations/{registrationId}", registrationId)
                                .header("X-User-Id", attendeeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(registrationId.toString()))
                .andExpect(jsonPath("$.tickets[0].status").value("ACTIVE"));
        mvc.perform(
                        get("/api/v1/organizer/events/{eventId}/registrations", eventId)
                                .principal(organizer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].attendeeEmail").value("alice@example.com"))
                .andExpect(jsonPath("$[0].finalAmount").value(125.50));
        mvc.perform(
                        get(
                                        "/api/v1/organizer/events/{eventId}/registrations/{registrationId}",
                                        eventId,
                                        registrationId)
                                .principal(organizer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventTitle").value("Launch event"))
                .andExpect(jsonPath("$.attendeeName").value("Alice"))
                .andExpect(jsonPath("$.createdAt").value("2026-08-21T10:15:30Z"));
    }

    @Test
    void anAttendeeCanAskForThePaymentLinkOfTheirPendingRegistration() throws Exception {
        when(service.paymentLink(registrationId, attendeeId)).thenReturn(
                PaymentAuthorizationResponse.builder()
                        .paymentId("ORDER-1")
                        .status("PENDING")
                        .paymentUrl("https://pay.payos.vn/web/link-1")
                        .message("Redirect to the PayOS checkout page")
                        .build());

        mvc.perform(post("/api/v1/attendee/registrations/{registrationId}/payment-link", registrationId)
                        .principal(attendee))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value("ORDER-1"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.paymentUrl").value("https://pay.payos.vn/web/link-1"));

        verify(service).paymentLink(registrationId, attendeeId);
    }

    @Test
    void registerIgnoresClientIdentityHeaders() throws Exception {
        when(service.register(
                        any(UUID.class),
                        any(UUID.class),
                        nullable(String.class),
                        nullable(String.class),
                        any(RegisterEventRequest.class)))
                .thenReturn(detail);
        mvc.perform(
                        post("/api/v1/events/{eventId}/registrations/register", eventId)
                                .principal(attendee)
                                .header("X-User-Id", UUID.randomUUID())
                                .header("X-User-Name", "Mallory")
                                .header("X-User-Email", "mallory@example.com")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"tickets\":[]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.attendeeId").value(attendeeId.toString()));
        verify(service)
                .register(eq(eventId), eq(attendeeId), eq("Alice"), eq("alice@example.com"), any());
    }

    @Test
    void orderMetricsAndReportExposeOrderOwnedReadFields() throws Exception {
        OrderMetricsResponse metrics =
                new OrderMetricsResponse(
                        eventId,
                        "Order",
                        3,
                        2,
                        2,
                        1,
                        0,
                        0,
                        4,
                        new BigDecimal("251.00"),
                        new BigDecimal("125.50"),
                        66.67);
        OrderRegistrationReportRowResponse row =
                new OrderRegistrationReportRowResponse(
                        registrationId,
                        attendeeId,
                        "Alice",
                        "alice@example.com",
                        "CONFIRMED",
                        new BigDecimal("125.50"),
                        new BigDecimal("125.50"),
                        Instant.parse("2026-08-21T10:15:30Z"));
        OrderItemReportRowResponse item =
                new OrderItemReportRowResponse(
                        UUID.randomUUID(), 2, new BigDecimal("125.50"), new BigDecimal("251.00"));
        OrderReportResponse report =
                new OrderReportResponse(eventId, "Order", metrics, List.of(row), List.of(item));
        when(service.metrics(eventId, organizerId)).thenReturn(metrics);
        when(service.report(eventId, organizerId)).thenReturn(report);

        mvc.perform(
                        get("/api/v1/organizer/events/{eventId}/order-metrics", eventId)
                                .principal(organizer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value("Order"))
                .andExpect(jsonPath("$.registrationCount").value(3))
                .andExpect(jsonPath("$.attendeeCount").value(2))
                .andExpect(jsonPath("$.ticketQuantity").value(4))
                .andExpect(jsonPath("$.averageOrderValue").value(125.50))
                .andExpect(jsonPath("$.completionRate").value(66.67));

        mvc.perform(
                        get("/api/v1/organizer/events/{eventId}/order-report", eventId)
                                .principal(organizer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value("Order"))
                .andExpect(jsonPath("$.metrics.completedAmount").value(251.00))
                .andExpect(jsonPath("$.registrations[0].attendeeEmail").value("alice@example.com"))
                .andExpect(jsonPath("$.itemBreakdown[0].unitPrice").value(125.50));
    }

    @Test
    void adminRefundEndpointsExposeQueueContextAndResolutionAudit() throws Exception {
        UUID refundId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-10-01T10:00:00Z");
        RefundRequestResponse pending = RefundRequestResponse.builder()
                .id(refundId)
                .registrationId(registrationId)
                .eventId(eventId)
                .attendeeId(attendeeId)
                .attendeeName("Alice")
                .attendeeEmail("alice@example.com")
                .registrationStatus("CANCELLED")
                .amount(new BigDecimal("125.50"))
                .reason("Payment received while the registration was being cancelled")
                .status("REQUIRED")
                .createdAt(createdAt)
                .build();
        RefundRequestResponse resolved = RefundRequestResponse.builder()
                .id(refundId)
                .registrationId(registrationId)
                .eventId(eventId)
                .attendeeId(attendeeId)
                .attendeeName("Alice")
                .attendeeEmail("alice@example.com")
                .registrationStatus("CANCELLED")
                .amount(new BigDecimal("125.50"))
                .reason(pending.getReason())
                .status("RESOLVED")
                .createdAt(createdAt)
                .resolvedAt(Instant.parse("2026-10-02T09:00:00Z"))
                .resolvedBy(organizerId)
                .resolutionNote("bank reference 123")
                .build();
        when(refundAdminService.queue("REQUIRED")).thenReturn(List.of(pending));
        when(refundAdminService.resolve(refundId, organizerId, "bank reference 123"))
                .thenReturn(resolved);

        mvc.perform(get("/api/v1/admin/refunds").principal(organizer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(refundId.toString()))
                .andExpect(jsonPath("$[0].registrationId").value(registrationId.toString()))
                .andExpect(jsonPath("$[0].eventId").value(eventId.toString()))
                .andExpect(jsonPath("$[0].attendeeEmail").value("alice@example.com"))
                .andExpect(jsonPath("$[0].registrationStatus").value("CANCELLED"))
                .andExpect(jsonPath("$[0].status").value("REQUIRED"))
                .andExpect(jsonPath("$[0].amount").value(125.50));

        mvc.perform(
                        post("/api/v1/admin/refunds/{id}/resolve", refundId)
                                .principal(organizer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"note\":\"bank reference 123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"))
                .andExpect(jsonPath("$.resolvedBy").value(organizerId.toString()))
                .andExpect(jsonPath("$.resolutionNote").value("bank reference 123"));

        verify(refundAdminService).resolve(refundId, organizerId, "bank reference 123");
    }

    private static ObjectMapper objectMapper() {
        return JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
    }
}
