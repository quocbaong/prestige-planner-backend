package com.prestigeplanner.order.unit;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"ORDER_PERSISTENCE_ENABLED=false", "ORDER_FLYWAY_ENABLED=false"})
@AutoConfigureMockMvc
class OrderSecurityBoundaryTest {
    @Autowired MockMvc mvc;

    @Test
    void anonymousAttendeeRouteIs401() throws Exception {
        mvc.perform(get("/api/v1/attendee/registrations")).andExpect(status().isUnauthorized());
    }

    @Test
    void organizerCannotUseAttendeeRoute() throws Exception {
        mvc.perform(
                        get("/api/v1/attendee/registrations")
                                .with(jwt().jwt(j -> j.claim("role", "ORGANIZER"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalEndpointRequiresServiceToken() throws Exception {
        mvc.perform(
                        get("/api/v1/internal/tickets")
                                .param("registrationId", "00000000-0000-0000-0000-000000000001"))
                .andExpect(status().isForbidden());
        String attendeeStatus = "/api/v1/internal/orders/events/00000000-0000-0000-0000-000000000001"
                + "/attendees/00000000-0000-0000-0000-000000000002/status";
        mvc.perform(get(attendeeStatus)).andExpect(status().isForbidden());
        mvc.perform(get(attendeeStatus).header("X-Service-Token", "wrong")).andExpect(status().isForbidden());
        mvc.perform(
                        get("/api/v1/internal/tickets")
                                .param("registrationId", "00000000-0000-0000-0000-000000000001")
                                .header("X-Service-Token", "wrong"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminRefundQueueRequiresAnAdmin() throws Exception {
        mvc.perform(get("/api/v1/admin/refunds")).andExpect(status().isUnauthorized());
        mvc.perform(
                        get("/api/v1/admin/refunds")
                                .with(jwt().jwt(j -> j.claim("role", "ATTENDEE"))))
                .andExpect(status().isForbidden());
        mvc.perform(
                        get("/api/v1/admin/refunds")
                                .with(jwt().jwt(j -> j.claim("role", "ORGANIZER"))))
                .andExpect(status().isForbidden());
    }
}
