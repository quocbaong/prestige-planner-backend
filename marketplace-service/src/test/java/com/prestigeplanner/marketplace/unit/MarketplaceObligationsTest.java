package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.controller.MarketplaceObligationsController;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MarketplaceObligationsTest {
    @Test
    void countsBookingsForEachRoleAndReturnsClearWhenNone() throws Exception {
        var bookings = mock(ServiceBookingRepository.class);
        var mvc = MockMvcBuilders.standaloneSetup(new MarketplaceObligationsController(bookings, "secret")).build();
        when(bookings.countOpenByOrganizerId("u1")).thenReturn(2L);
        when(bookings.countOpenByVendorId("u1")).thenReturn(1L, 0L);
        mvc.perform(get("/api/v1/internal/marketplace/obligations").header("X-Service-Token", "secret")
                .param("userId", "u1").param("role", "ORGANIZER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers[0].source").value("marketplace-service"))
                .andExpect(jsonPath("$.blockers[0].code").value("OPEN_BOOKINGS"))
                .andExpect(jsonPath("$.blockers[0].message").isNotEmpty())
                .andExpect(jsonPath("$.blockers[0].count").value(2));
        var vendor = get("/api/v1/internal/marketplace/obligations").header("X-Service-Token", "secret")
                .param("userId", "u1").param("role", "VENDOR");
        mvc.perform(vendor).andExpect(status().isOk()).andExpect(jsonPath("$.blockers[0].count").value(1));
        mvc.perform(vendor).andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(true))
                .andExpect(jsonPath("$.blockers").isEmpty());
        verify(bookings).countOpenByOrganizerId("u1");
        verify(bookings, times(2)).countOpenByVendorId("u1");
        verifyNoMoreInteractions(bookings);
    }

    @Test
    void rejectsMissingWrongAndBlankConfiguredTokensAndInvalidRole() throws Exception {
        var bookings = mock(ServiceBookingRepository.class);
        var mvc = MockMvcBuilders.standaloneSetup(new MarketplaceObligationsController(bookings, "secret")).build();
        mvc.perform(get("/api/v1/internal/marketplace/obligations").param("userId", "u1").param("role", "VENDOR"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/internal/marketplace/obligations").header("X-Service-Token", "wrong")
                .param("userId", "u1").param("role", "VENDOR")).andExpect(status().isUnauthorized());
        var blank = MockMvcBuilders.standaloneSetup(new MarketplaceObligationsController(bookings, " ")).build();
        blank.perform(get("/api/v1/internal/marketplace/obligations").header("X-Service-Token", " ")
                .param("userId", "u1").param("role", "VENDOR")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/internal/marketplace/obligations").header("X-Service-Token", "secret")
                .param("userId", "u1").param("role", "ATTENDEE")).andExpect(status().isBadRequest());
        verifyNoInteractions(bookings);
    }
}
