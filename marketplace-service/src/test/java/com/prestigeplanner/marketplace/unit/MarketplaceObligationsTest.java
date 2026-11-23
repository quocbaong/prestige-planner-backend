package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.controller.MarketplaceObligationsController;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect")
class MarketplaceObligationsTest {
    @Autowired private ServiceBookingRepository repository;

    @ParameterizedTest
    @CsvSource({"REQUESTED,false,1", "ACCEPTED,false,1", "CONFIRMED,false,1", "IN_PROGRESS,false,1",
            "COMPLETED,false,1", "DISPUTED,false,1", "WORK_ACCEPTED,false,1", "WORK_ACCEPTED,true,0",
            "CANCELLED,false,0", "REFUNDED,false,0"})
    void countsActualOpenStatesForBothOwners(String state, boolean settled, long expected) {
        repository.saveAndFlush(ServiceBooking.builder().id("BKG-obligation").serviceId("service")
                .serviceName("Service").organizerId("own-organizer").vendorId("own-vendor").status(state)
                .settledAt(settled ? java.time.Instant.now() : null).build());
        org.junit.jupiter.api.Assertions.assertEquals(expected, repository.countOpenByOrganizerId("own-organizer"));
        org.junit.jupiter.api.Assertions.assertEquals(expected, repository.countOpenByVendorId("own-vendor"));
        org.junit.jupiter.api.Assertions.assertEquals(0, repository.countOpenByOrganizerId("other"));
        org.junit.jupiter.api.Assertions.assertEquals(0, repository.countOpenByVendorId("other"));
    }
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
