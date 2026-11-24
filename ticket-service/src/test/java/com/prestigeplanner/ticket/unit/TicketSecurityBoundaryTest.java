package com.prestigeplanner.ticket.unit;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@org.springframework.test.context.TestPropertySource(properties = "prestigeplanner.ticket.qr.secret=test-only-qr-secret-at-least-32-characters")
@SpringBootTest(properties = {"TICKET_PERSISTENCE_ENABLED=false", "TICKET_FLYWAY_ENABLED=false"})
@AutoConfigureMockMvc
class TicketSecurityBoundaryTest {
    @Autowired MockMvc mvc;

    @Test
    void anonymousOrganizerRouteIs401() throws Exception {
        mvc.perform(
                        get(
                                "/api/v1/organizer/events/00000000-0000-0000-0000-000000000001/ticket-types"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void attendeeCannotUseOrganizerRoute() throws Exception {
        mvc.perform(
                        get("/api/v1/organizer/events/00000000-0000-0000-0000-000000000001/ticket-types")
                                .with(jwt().jwt(j -> j.claim("role", "ATTENDEE"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void policyRequiresOrganizer() throws Exception {
        mvc.perform(get("/api/v1/tickets/check-in-policy")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/tickets/check-in-policy").with(jwt().jwt(j -> j.claim("role", "ATTENDEE"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalEndpointRequiresServiceToken() throws Exception {
        mvc.perform(
                        get(
                                "/api/v1/internal/event-compatibility/events/00000000-0000-0000-0000-000000000001/ticket-types"))
                .andExpect(status().isForbidden());
        mvc.perform(
                        get("/api/v1/internal/event-compatibility/events/00000000-0000-0000-0000-000000000001/ticket-types")
                                .header("X-Service-Token", "wrong"))
                .andExpect(status().isForbidden());
    }
}
