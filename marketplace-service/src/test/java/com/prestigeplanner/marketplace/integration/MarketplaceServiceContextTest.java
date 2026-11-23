package com.prestigeplanner.marketplace.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.MarketplaceServiceApplication;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = MarketplaceServiceApplication.class)
@AutoConfigureMockMvc
class MarketplaceServiceContextTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper json;

    @Test
    void contextLoads() { }

    @Test
    void storedTimesLeaveWithTheirZoneSoBrowsersDoNotShiftThem() throws Exception {
        // Columns are zone-less and hold the JVM's wall-clock time; without a zone the browser reads them as local time.
        LocalDateTime created = LocalDateTime.of(2026, 11, 23, 18, 19, 26, 597_000_000);
        ServiceBooking booking = ServiceBooking.builder().id("BKG-1").createdAt(created).build();

        String body = json.writeValueAsString(booking);

        String expected = created.atZone(ZoneId.systemDefault()).toInstant().toString();
        assertThat(json.readTree(body).get("createdAt").asText()).isEqualTo(expected).endsWith("Z");
    }

    @Test
    void healthProbesReturnStableUpResponse() throws Exception {
        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
