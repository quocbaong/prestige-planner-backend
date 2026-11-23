package com.prestigeplanner.marketplace.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.controller.MarketplaceController;
import com.prestigeplanner.marketplace.entity.ServicePackage;
import com.prestigeplanner.marketplace.entity.VendorChatMetrics;
import com.prestigeplanner.marketplace.kafka.VendorChatMetricsConsumer;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import com.prestigeplanner.marketplace.repository.VendorChatMetricsRepository;
import com.prestigeplanner.marketplace.service.impl.MarketplaceServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VendorChatMetricsTest {
    @Test
    void consumerValidatesAndForwardsMetrics() throws Exception {
        var repository = mock(VendorChatMetricsRepository.class);
        var consumer = new VendorChatMetricsConsumer(new ObjectMapper(), repository);
        consumer.consume("{\"eventType\":\"VendorChatMetricsUpdated\",\"payload\":{\"vendorId\":\"v1\",\"version\":2,\"responseRate\":75,\"avgResponseMinutes\":15}}");
        verify(repository).updateIfNewer("v1", 2, 75.0, 15);
        consumer.consume("{\"eventType\":\"Other\"}");
        assertThrows(IllegalArgumentException.class, () -> consumer.consume("{\"eventType\":\"VendorChatMetricsUpdated\",\"payload\":{\"vendorId\":\"v1\",\"version\":1,\"responseRate\":101}}"));
        verifyNoMoreInteractions(repository);
    }

    @Test
    void publicListRanksUsingResponseRateAndExistingFields() {
        var packages = mock(ServicePackageRepository.class);
        var bookings = mock(ServiceBookingRepository.class);
        var metrics = mock(VendorChatMetricsRepository.class);
        var low = ServicePackage.builder().id("low").vendorId("v1").rating(5.0).bookingsCount(0).vendorVerified(true).build();
        var high = ServicePackage.builder().id("high").vendorId("v2").rating(5.0).bookingsCount(0).vendorVerified(true).build();
        var slow = mock(VendorChatMetrics.class);
        when(slow.getVendorId()).thenReturn("v1");
        when(slow.getResponseRate()).thenReturn(20.0);
        when(slow.getAvgResponseMinutes()).thenReturn(60);
        when(packages.findAll(any(Specification.class))).thenReturn(List.of(low, high));
        when(metrics.findAllById(anyIterable())).thenReturn(List.of(slow));
        var service = new MarketplaceServiceImpl(packages, bookings, null, metrics, null, null, null, null);
        assertEquals(List.of("low", "high"), service.getServices("ACTIVE", null, null, null, null, null).stream().map(ServicePackage::getId).toList());
        assertEquals(List.of("high", "low"), service.getRankedServices("ACTIVE", null, null, null, null, null).stream().map(ServicePackage::getId).toList());
        var controller = new MarketplaceController(service, null, null, null, null, null);
        var result = controller.getServices("ACTIVE", null, null, null, null, null).getBody();
        assertNotNull(result);
        assertEquals(List.of("high", "low"), result.stream().map(ServicePackage::getId).toList());
        assertEquals(0.80, high.getRankScore(), 0.000001);
        assertEquals(0.60, low.getRankScore(), 0.000001);
        assertEquals(60, low.getVendorAvgResponseMinutes());
    }
}
