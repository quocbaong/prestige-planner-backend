package com.prestigeplanner.ticket.contract;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.ticket.exception.TicketConflictException;
import com.prestigeplanner.ticket.exception.TicketExceptionHandler;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pins the producer half of the ticket-service/order-service error contract: a conflict's
 * distinguishing code must reach the wire in the body's {@code code} field, not be folded
 * into the constant {@code TICKET_CONFLICT}. order-service reads this field and re-emits
 * it, so a change here silently breaks checkout error reporting.
 */
class TicketConflictCodeContractTest {
    @RestController
    static class ThrowingController {
        @GetMapping("/conflict/{code}")
        String conflict(@PathVariable String code) {
            throw new TicketConflictException(code, "human readable detail");
        }
    }

    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new ThrowingController())
                    .setControllerAdvice(new TicketExceptionHandler())
                    .build();

    @ParameterizedTest
    @ValueSource(
            strings = {
                "TICKETS_UNAVAILABLE",
                "MAX_PER_ORDER_EXCEEDED",
                "TICKETS_NOT_ON_SALE",
                "ATTENDEE_LIMIT_EXCEEDED",
                "FULFILLMENT_CAPACITY_CONFLICT",
                "TICKET_ISSUANCE_PAYLOAD_MISMATCH"
            })
    void conflictCodeSurvivesToTheWire(String code) throws Exception {
        mvc.perform(get("/conflict/{code}", code))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").value("human readable detail"));
    }
}
