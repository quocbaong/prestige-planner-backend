package com.prestigeplanner.order.unit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.prestigeplanner.order.exception.IdempotencyClaimLostException;
import com.prestigeplanner.order.exception.OrderExceptionHandler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class OrderExceptionHandlerTest {
    @RestController
    static class ThrowingController {
        @GetMapping("/missing")
        void missing() {
            throw new EmptyResultDataAccessException(1);
        }

        @GetMapping("/duplicate")
        void duplicate() {
            throw new DataIntegrityViolationException("duplicate key value violates unique constraint");
        }

        @GetMapping("/claim-lost")
        void claimLost() {
            throw new IdempotencyClaimLostException();
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc =
                MockMvcBuilders.standaloneSetup(new ThrowingController())
                        .setControllerAdvice(new OrderExceptionHandler())
                        .build();
    }

    @Test
    void missingRegistrationMapsToNotFoundNotInternalError() throws Exception {
        mvc.perform(get("/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"));
    }

    @Test
    void dataIntegrityViolationMapsToConflictNotInternalError() throws Exception {
        mvc.perform(get("/duplicate"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORDER_CONFLICT_DUPLICATE"));
    }

    @Test
    void lostIdempotencyClaimMapsToConflictNotInternalError() throws Exception {
        mvc.perform(get("/claim-lost"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_IN_PROGRESS"));
    }
}
