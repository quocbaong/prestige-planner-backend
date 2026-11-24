package com.prestigeplanner.ticket.contract;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.controller.TicketCheckInController;
import com.prestigeplanner.ticket.controller.TicketReportController;
import com.prestigeplanner.ticket.controller.TicketTypeController;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;
import com.prestigeplanner.ticket.service.impl.TicketCheckInServiceImpl;
import com.prestigeplanner.ticket.service.impl.TicketReportServiceImpl;
import com.prestigeplanner.ticket.service.impl.TicketTypeServiceImpl;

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

class TicketHttpContractTest {
    private MockMvc mvc;
    private TicketApplicationService service;
    private UUID eventId;
    private UUID typeId;
    private TicketTypeResponse type;
    private UUID organizerId;
    private Authentication organizer;

    @BeforeEach
    void setUp() {
        service = mock(TicketApplicationService.class);
        eventId = UUID.randomUUID();
        organizerId = UUID.randomUUID();
        Jwt jwt =
                Jwt.withTokenValue("test-token")
                        .header("alg", "none")
                        .subject("organizer@example.com")
                        .claim("userId", organizerId.toString())
                        .claim("role", "ORGANIZER")
                        .build();
        organizer = new JwtAuthenticationToken(jwt);
        typeId = UUID.randomUUID();
        Instant now = Instant.parse("2026-08-21T10:15:30Z");
        type =
                new TicketTypeResponse(
                        typeId,
                        eventId,
                        "VIP",
                        "Front row",
                        new BigDecimal("125.50"),
                        100,
                        4,
                        10,
                        now,
                        now,
                        true,
                        now,
                        now);
        mvc =
                MockMvcBuilders.standaloneSetup(
                                new TicketTypeController(new TicketTypeServiceImpl(service)),
                                new TicketCheckInController(new TicketCheckInServiceImpl(service)),
                                new TicketReportController(new TicketReportServiceImpl(service)))
                        .setMessageConverters(
                                new MappingJackson2HttpMessageConverter(objectMapper()))
                        .defaultRequest(get("/").principal(organizer))
                        .build();
    }

    @Test
    void ticketTypeCrudKeepsLegacyJsonFieldsAndStatuses() throws Exception {
        when(service.list(eventId, organizerId)).thenReturn(List.of(type));
        when(service.create(eq(eventId), eq(organizerId), any())).thenReturn(type);
        when(service.update(eq(eventId), eq(organizerId), eq(typeId), any())).thenReturn(type);

        mvc.perform(get("/api/v1/organizer/events/{eventId}/ticket-types", eventId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(typeId.toString()))
                .andExpect(jsonPath("$[0].eventId").value(eventId.toString()))
                .andExpect(jsonPath("$[0].name").value("VIP"))
                .andExpect(jsonPath("$[0].description").value("Front row"))
                .andExpect(jsonPath("$[0].price").value(125.50))
                .andExpect(jsonPath("$[0].totalQuantity").value(100))
                .andExpect(jsonPath("$[0].soldQuantity").value(4))
                .andExpect(jsonPath("$[0].maxPerOrder").value(10))
                .andExpect(jsonPath("$[0].saleStartDate").value("2026-08-21T10:15:30Z"))
                .andExpect(jsonPath("$[0].isActive").value(true));

        String request =
                """
                {"name":"VIP","description":"Front row","price":125.50,
                 "totalQuantity":100,"maxPerOrder":10,
                 "saleStartDate":"2026-08-21T10:15:30Z",
                 "saleEndDate":"2026-09-21T10:15:30Z"}
                """;
        mvc.perform(
                        post("/api/v1/organizer/events/{eventId}/ticket-types", eventId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(request))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(typeId.toString()))
                .andExpect(jsonPath("$.updatedAt").value("2026-08-21T10:15:30Z"));

        mvc.perform(
                        put("/api/v1/organizer/events/{eventId}/ticket-types/{id}", eventId, typeId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {"price":130.00,"isActive":true}
                                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("VIP"))
                .andExpect(jsonPath("$.price").value(125.50));

        mvc.perform(delete("/api/v1/organizer/events/{eventId}/ticket-types/{id}", eventId, typeId))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(service).delete(eventId, organizerId, typeId);
    }

    @Test
    void checkInReturnsScannerSafeFields() throws Exception {
        UUID ticketId = UUID.randomUUID();
        CheckInResultResponse item = new CheckInResultResponse(ticketId, eventId, "TKT-ABCD1234", "Holder", "VIP", "USED", Instant.parse("2026-08-21T11:00:00Z"));
        when(service.checkin(any(), eq(organizerId))).thenReturn(item);
        mvc.perform(post("/api/v1/tickets/check-in").contentType(MediaType.APPLICATION_JSON)
                .content("{\"eventId\":\"" + eventId + "\",\"token\":\"PPQ1.example\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketId").value(ticketId.toString()))
                .andExpect(jsonPath("$.holderName").value("Holder"))
                .andExpect(jsonPath("$.ticketTypeName").value("VIP"))
                .andExpect(jsonPath("$.status").value("USED"))
                .andExpect(jsonPath("$.checkedInAt").value("2026-08-21T11:00:00Z"))
                .andExpect(jsonPath("$.holderEmail").doesNotExist())
                .andExpect(jsonPath("$.holderPhone").doesNotExist())
                .andExpect(jsonPath("$.qrCodeToken").doesNotExist());
    }

    @Test
    void checkInPolicyUsesServiceConfiguration() throws Exception {
        when(service.checkInPolicy()).thenReturn(java.util.Map.of("opensBeforeMinutes", 150L, "closesAfterStartMinutes", 40L));
        mvc.perform(get("/api/v1/tickets/check-in-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.opensBeforeMinutes").value(150))
                .andExpect(jsonPath("$.closesAfterStartMinutes").value(40));
    }

    @Test
    void ticketMetricsAndReportExposeTicketOwnedReadFields() throws Exception {
        UUID registrationId = UUID.randomUUID();
        TicketMetricResponse metrics =
                new TicketMetricResponse(eventId, 4, 3, 1, 0, 25.0, 100, 96, 4, 1);
        TicketReportRowResponse item =
                new TicketReportRowResponse(
                        UUID.randomUUID(),
                        "TKT-REPORT01",
                        "VIP",
                        new BigDecimal("125.50"),
                        "USED",
                        "QR-report",
                        "https://res.cloudinary.com/test/image/upload/prestigeplanner/qrcodes/static-report.png",
                        Instant.parse("2026-08-21T11:00:00Z"), null, null, registrationId);
        TicketReportResponse report =
                new TicketReportResponse(eventId, "Ticket", metrics, List.of(type), List.of(item));
        when(service.metrics(eventId, organizerId)).thenReturn(metrics);
        when(service.report(eventId, organizerId)).thenReturn(report);

        mvc.perform(get("/api/v1/organizer/events/{eventId}/ticket-metrics", eventId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.soldTickets").value(4))
                .andExpect(jsonPath("$.totalCapacity").value(100))
                .andExpect(jsonPath("$.availableTickets").value(96))
                .andExpect(jsonPath("$.qrIssuedTickets").value(4))
                .andExpect(jsonPath("$.ticketTypeCount").value(1));

        mvc.perform(get("/api/v1/organizer/events/{eventId}/ticket-report", eventId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.owner").value("Ticket"))
                .andExpect(jsonPath("$.ticketTypes[0].price").value(125.50))
                .andExpect(jsonPath("$.tickets[0].registrationId").value(registrationId.toString()))
                .andExpect(jsonPath("$.tickets[0].status").value("USED"))
                .andExpect(jsonPath("$.tickets[0].checkedInAt").value("2026-08-21T11:00:00Z"))
                .andExpect(jsonPath("$.tickets[0].qrCodeToken").value("QR-report"));
    }

    private static ObjectMapper objectMapper() {
        return JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
    }
}
