package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.controller.InternalAttendeeStatusController;
import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.repository.RegistrationRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InternalAttendeeStatusControllerTest {
    @Test
    void returnsConfirmedRegistrationCodeOrPreSale() {
        var repository = mock(RegistrationRepository.class);
        var controller = new InternalAttendeeStatusController(repository);
        var event = UUID.randomUUID();
        var attendee = UUID.randomUUID();
        when(repository.findFirstByEventIdAndAttendeeIdAndStatusOrderByConfirmedAtDescIdAsc(event, attendee, "CONFIRMED"))
                .thenReturn(Optional.of(Registration.builder().orderNumber("ORDER-1").build()), Optional.empty());
        var confirmed = controller.status(event, attendee);
        assertThat(confirmed.hasConfirmedTicket()).isTrue();
        assertThat(confirmed.registrationCode()).isEqualTo("ORDER-1");
        var preSale = controller.status(event, attendee);
        assertThat(preSale.hasConfirmedTicket()).isFalse();
        assertThat(preSale.registrationCode()).isNull();
    }
}
