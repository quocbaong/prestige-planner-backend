package com.prestigeplanner.event.controller;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventOnlineConfig;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EventInternalControllerTest {
    private final EventRepository events = mock(EventRepository.class);
    private final EventOnlineConfigRepository onlineConfigs = mock(EventOnlineConfigRepository.class);
    private final UUID eventId = UUID.randomUUID();
    private final UUID organizerId = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(
                new EventInternalController(events, onlineConfigs, "service-token"))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(
                        Jackson2ObjectMapperBuilder.json()
                                .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                                .build()))
                .build();
        Event event = new Event();
        event.setOrganizerId(organizerId);
        event.setStatus(EventStatus.PUBLISHED);
        event.setStartDate(Instant.parse("2026-11-24T10:00:00Z"));
        event.setEndDate(Instant.parse("2026-11-24T12:00:00Z"));
        when(events.byId(eventId)).thenReturn(Optional.of(event));
    }

    @Test
    void ownershipReportsOnlineWhenConfigExists() throws Exception {
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.of(new EventOnlineConfig()));
        assertOwnership(true);
    }

    @Test
    void ownershipReportsOfflineWhenConfigIsAbsent() throws Exception {
        when(onlineConfigs.findByEventId(eventId)).thenReturn(Optional.empty());
        assertOwnership(false);
    }

    private void assertOwnership(boolean online) throws Exception {
        mvc.perform(get("/api/v1/internal/events/{id}/ownership", eventId)
                        .header("X-Service-Token", "service-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isOnline").value(online))
                .andExpect(jsonPath("$.organizerId").value(organizerId.toString()))
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.startDate").value("2026-11-24T10:00:00Z"))
                .andExpect(jsonPath("$.endDate").value("2026-11-24T12:00:00Z"));
    }

    @Test
    void rejectsWrongServiceToken() throws Exception {
        mvc.perform(get("/api/v1/internal/events/{id}/ownership", eventId)
                        .header("X-Service-Token", "wrong"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(events, onlineConfigs);
    }
}
