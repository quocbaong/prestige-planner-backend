package com.prestigeplanner.marketplace.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.kafka.VendorRoleRevokedConsumer;
import com.prestigeplanner.marketplace.repository.ServicePackageRepository;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class VendorRoleRevokedConsumerTest {
    @Test
    void onlyAttendeeRoleChangesDeactivatePackagesAndRedeliveryIsSafe() throws Exception {
        var packages = mock(ServicePackageRepository.class);
        var consumer = new VendorRoleRevokedConsumer(new ObjectMapper(), packages);
        consumer.consume("{\"eventType\":\"Other\",\"payload\":{\"role\":\"ATTENDEE\",\"userId\":\"v1\"}}");
        consumer.consume("{\"eventType\":\"UserRoleChanged\",\"payload\":{\"role\":\"VENDOR\",\"userId\":\"v1\"}}");
        verifyNoInteractions(packages);
        String event = "{\"eventType\":\"UserRoleChanged\",\"payload\":{\"role\":\"ATTENDEE\",\"userId\":\"v1\"}}";
        when(packages.deactivateForVendor("v1")).thenReturn(2, 0);
        consumer.consume(event);
        consumer.consume(event);
        verify(packages, times(2)).deactivateForVendor("v1");
        verifyNoMoreInteractions(packages);
        assertThrows(IllegalArgumentException.class, () -> consumer.consume(
                "{\"eventType\":\"UserRoleChanged\",\"payload\":{\"role\":\"ATTENDEE\"}}"));
    }
}
