package com.prestigeplanner.event.unit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.event.client.*;
import com.prestigeplanner.event.config.*;
import com.prestigeplanner.event.controller.AdminEventController;
import com.prestigeplanner.event.controller.OrganizerEventController;
import com.prestigeplanner.event.controller.PublicEventController;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.service.AdminEventService;
import com.prestigeplanner.event.service.EventManagementService;
import com.prestigeplanner.event.service.EventQueryService;
import com.prestigeplanner.event.service.ReviewService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

@WebMvcTest(
        controllers = {
            PublicEventController.class,
            OrganizerEventController.class,
            AdminEventController.class
        },
        properties =
                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:9999/jwks")
@Import(SecurityConfig.class)
class EventSecurityWebTest {
    @Autowired MockMvc mvc;
    @MockBean EventQueryService queries;
    @MockBean EventManagementService management;
    @MockBean AdminEventService admin;
    @MockBean ReviewService reviews;

    @Test
    void publicEventsDoNotRequireAuthentication() throws Exception {
        EventPageResponse page = new EventPageResponse();
        page.setContent(List.of());
        when(queries.page(any(), any(Integer.class), any(Integer.class))).thenReturn(page);
        mvc.perform(get("/api/v1/events").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
    }

    @Test
    void publicCitiesAndIsoDateParametersBindWithoutAuthentication() throws Exception {
        when(queries.cities()).thenReturn(List.of("Bangkok", "Chiang Mai"));
        mvc.perform(get("/api/v1/events/cities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0]").value("Bangkok"))
                .andExpect(jsonPath("$[1]").value("Chiang Mai"));

        EventPageResponse page = new EventPageResponse();
        page.setContent(List.of());
        when(queries.page(any(), any(Integer.class), any(Integer.class))).thenReturn(page);
        mvc.perform(get("/api/v1/events")
                        .param("startDateFrom", "2026-12-14T00:00:00Z")
                        .param("startDateTo", "2026-12-31T00:00:00Z")
                        .param("city", "Bangkok").param("sort", "soonest"))
                .andExpect(status().isOk());
        var filter = org.mockito.ArgumentCaptor.forClass(EventFilterRequest.class);
        org.mockito.Mockito.verify(queries).page(filter.capture(), org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(20));
        org.assertj.core.api.Assertions.assertThat(filter.getValue().getStartDateFrom())
                .isEqualTo(java.time.Instant.parse("2026-12-14T00:00:00Z"));
        org.assertj.core.api.Assertions.assertThat(filter.getValue().getStartDateTo())
                .isEqualTo(java.time.Instant.parse("2026-12-31T00:00:00Z"));
        org.assertj.core.api.Assertions.assertThat(filter.getValue().getSort()).isEqualTo("soonest");
    }

    @Test
    void publicEventDetailIsReadableWithoutAuthentication() throws Exception {
        UUID id = UUID.randomUUID();
        EventDetailResponse detail = new EventDetailResponse();
        detail.setId(id);
        detail.setSlug("gala-night-2026");
        when(queries.detail(id)).thenReturn(detail);

        // The public URL carries the immutable id, so opening an event needs no token. The echoed
        // id is the point of the assertion: the path variable binds as a UUID, so a slug-shaped
        // one would have failed conversion with a 400 long before reaching the service.
        mvc.perform(get("/api/v1/events/{id}", id).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.slug").value("gala-night-2026"));
    }

    @Test
    void organizerRouteRejectsAttendeeAndAcceptsOwnerRole() throws Exception {
        UUID userId = UUID.randomUUID();
        when(management.findByOwner(userId)).thenReturn(List.of());
        mvc.perform(
                        get("/api/v1/organizer/events")
                                .with(
                                        jwt().jwt(j -> j.claim("userId", userId.toString()))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ATTENDEE"))))
                .andExpect(status().isForbidden());
        mvc.perform(
                        get("/api/v1/organizer/events")
                                .with(
                                        jwt().jwt(j -> j.claim("userId", userId.toString()))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ORGANIZER"))))
                .andExpect(status().isOk());
    }

    @Test
    void adminRouteRequiresAdminRole() throws Exception {
        when(admin.findAll(null)).thenReturn(List.of());
        mvc.perform(
                        get("/api/v1/admin/events")
                                .with(
                                        jwt().authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ORGANIZER"))))
                .andExpect(status().isForbidden());
        mvc.perform(
                        get("/api/v1/admin/events")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    @Test
    void invalidCreateReturnsCompatibleValidationEnvelope() throws Exception {
        UUID userId = UUID.randomUUID();
        mvc.perform(
                        post("/api/v1/organizer/events")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}")
                                .with(
                                        jwt().jwt(j -> j.claim("userId", userId.toString()))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_ORGANIZER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EVENT_VALIDATION_FAILED"))
                .andExpect(jsonPath("$.correlationId").exists());
    }
}
