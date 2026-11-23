package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentSecurityConfig;
import com.prestigeplanner.payment.config.PaymentServiceTokenFilter;
import com.prestigeplanner.payment.controller.BookingAdminFinanceController;
import com.prestigeplanner.payment.service.BookingAdminFinanceService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A missing required query parameter is the caller's mistake: 400 naming the parameter, never a 500. */
@WebMvcTest(BookingAdminFinanceController.class)
@Import({PaymentSecurityConfig.class, PaymentServiceTokenFilter.class})
@TestPropertySource(properties = {"prestigeplanner.payment.persistence-enabled=true",
        "prestigeplanner.payment.service-token=test-token"})
class MissingRequestParameterTest {
    @Autowired MockMvc mvc;
    @MockBean BookingAdminFinanceService service;
    @MockBean JwtDecoder decoder;

    @ParameterizedTest
    @ValueSource(strings = {"booking-refunds", "booking-shortfalls"})
    void missingStatusIsBadRequest(String list) throws Exception {
        mvc.perform(get("/api/v1/admin/finance/" + list)
                        .with(jwt().jwt(j -> j.subject(UUID.randomUUID().toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_INVALID_REQUEST"))
                .andExpect(jsonPath("$.details[0]").value("status: required"));
        verifyNoInteractions(service);
    }
}
