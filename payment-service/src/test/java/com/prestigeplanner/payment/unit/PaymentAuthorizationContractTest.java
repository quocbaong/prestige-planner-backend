package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentSecurityConfig;
import com.prestigeplanner.payment.config.PaymentServiceTokenFilter;
import com.prestigeplanner.payment.controller.PaymentFinanceController;
import com.prestigeplanner.payment.dto.response.FinanceOverviewResponse;
import com.prestigeplanner.payment.dto.response.EscrowHoldResponse;
import java.util.List;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import com.prestigeplanner.payment.service.PaymentReportService;
import com.prestigeplanner.payment.service.WithdrawalProofService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(PaymentFinanceController.class)
@Import({PaymentSecurityConfig.class, PaymentServiceTokenFilter.class})
@TestPropertySource(properties = {"prestigeplanner.payment.persistence-enabled=true",
        "prestigeplanner.payment.service-token=test-token"})
class PaymentAuthorizationContractTest {
    @org.springframework.boot.test.mock.mockito.MockBean
    com.prestigeplanner.payment.service.BookingSettlementService bookingSettlement;

    @Autowired MockMvc mvc;
    @MockBean PaymentFinanceService finance;
    @MockBean PaymentReportService reports;
    @MockBean EscrowService escrow;
    @MockBean WithdrawalProofService proofs;
    @MockBean JwtDecoder jwtDecoder;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"bookingId", "vendorId", "paymentKind"})
    void bookingAuthorizationRequiresBookingFields(String missing) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var body = json.createObjectNode().put("registrationId", UUID.randomUUID().toString())
                .put("userId", UUID.randomUUID().toString()).put("amount", 100000).put("provider", "PAYOS")
                .put("purpose", "SERVICE_BOOKING").put("payeeType", "VENDOR")
                .put("bookingId", "BKG-2026-001").put("vendorId", UUID.randomUUID().toString())
                .put("paymentKind", "DEPOSIT");
        body.remove(missing);
        mvc.perform(post("/api/v1/internal/payments/authorize").header("X-Service-Token", "test-token")
                        .contentType(APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(finance);
    }

    @Test
    void ticketAuthorizationWithoutNewFieldsKeepsExistingContract() throws Exception {
        UUID registration = UUID.randomUUID(), user = UUID.randomUUID();
        when(finance.authorize(registration, user, null, null, BigDecimal.TEN, "Ticket", "PAYOS"))
                .thenReturn(new com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse(
                        "123", "PENDING", "https://pay.payos.vn/ticket", "Checkout"));
        mvc.perform(post("/api/v1/internal/payments/authorize").header("X-Service-Token", "test-token")
                        .contentType(APPLICATION_JSON).content("""
                        {"registrationId":"%s","userId":"%s","amount":10,"description":"Ticket","provider":"PAYOS"}
                        """.formatted(registration, user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paymentId").value("123"))
                .andExpect(jsonPath("$.paymentUrl").value("https://pay.payos.vn/ticket"));
        verify(finance).authorize(registration, user, null, null, BigDecimal.TEN, "Ticket", "PAYOS");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"DEPOSIT", "SHORTFALL"})
    void bookingAuthorizationPassesMetadataToService(String kind) throws Exception {
        UUID registration = UUID.randomUUID(), user = UUID.randomUUID(), vendor = UUID.randomUUID();
        var context = new com.prestigeplanner.payment.provider.PaymentContext(
                "SERVICE_BOOKING", "VENDOR", vendor, "BKG-2026-001", kind);
        when(finance.authorize(registration, user, null, null, BigDecimal.TEN, null, "PAYOS", context))
                .thenReturn(new com.prestigeplanner.payment.dto.response.PaymentAuthorizationResponse(
                        "456", "PENDING", "https://pay.payos.vn/booking", "Checkout"));
        mvc.perform(post("/api/v1/internal/payments/authorize").header("X-Service-Token", "test-token")
                        .contentType(APPLICATION_JSON).content("""
                        {"registrationId":"%s","userId":"%s","amount":10,"provider":"PAYOS",
                         "purpose":"SERVICE_BOOKING","payeeType":"VENDOR","vendorId":"%s",
                         "bookingId":"BKG-2026-001","paymentKind":"%s"}
                        """.formatted(registration, user, vendor, kind)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paymentId").value("456"));
        verify(finance).authorize(registration, user, null, null, BigDecimal.TEN, null, "PAYOS", context);
    }

    @Test
    void organizerRouteRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/v1/organizer/finance/overview"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void organizerCanReadOwnFinance() throws Exception {
        UUID organizer = UUID.randomUUID();
        when(finance.overview(organizer)).thenReturn(FinanceOverviewResponse.builder()
                .totalRevenue(BigDecimal.ZERO).platformFee(BigDecimal.ZERO).refund(BigDecimal.ZERO)
                .netRevenue(BigDecimal.ZERO).availableBalance(BigDecimal.ZERO)
                .pendingWithdrawals(BigDecimal.ZERO).build());

        mvc.perform(get("/api/v1/organizer/finance/overview")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))
                                .jwt(jwt -> jwt.claim("userId", organizer.toString()).claim("role", "ORGANIZER"))))
                .andExpect(status().isOk());
    }

    @Test
    void organizerCannotReadAdminFinance() throws Exception {
        mvc.perform(get("/api/v1/admin/finance/overview")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))
                                .jwt(jwt -> jwt.claim("userId", UUID.randomUUID().toString()).claim("role", "ORGANIZER"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void onlyAdminCanProcessWithdrawal() throws Exception {
        UUID withdrawalId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        when(finance.processWithdrawal(withdrawalId, adminId, "COMPLETED", "Transferred", null))
                .thenReturn(com.prestigeplanner.payment.dto.response.WithdrawalResponse.builder()
                        .id(withdrawalId).status("COMPLETED").build());

        mvc.perform(post("/api/v1/admin/finance/withdrawals/{id}/process", withdrawalId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"status\":\"COMPLETED\",\"adminNote\":\"Transferred\"}")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))
                                .jwt(jwt -> jwt.claim("userId", UUID.randomUUID().toString())
                                        .claim("role", "ORGANIZER"))))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/admin/finance/withdrawals/{id}/process", withdrawalId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"status\":\"COMPLETED\",\"adminNote\":\"Transferred\"}")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))
                                .jwt(jwt -> jwt.claim("userId", adminId.toString())
                                        .claim("role", "ADMIN"))))
                .andExpect(status().isOk());

        verify(finance).processWithdrawal(withdrawalId, adminId, "COMPLETED", "Transferred", null);
    }

    @Test
    void adminCanListEscrowHolds() throws Exception {
        UUID holdId = UUID.randomUUID();
        when(escrow.listHolds("HELD")).thenReturn(List.of(
                EscrowHoldResponse.builder()
                        .id(holdId)
                        .amount(new BigDecimal("100000.00"))
                        .status("HELD")
                        .build()));

        mvc.perform(get("/api/v1/admin/finance/escrow/holds")
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))
                                .jwt(jwt -> jwt.claim("userId", UUID.randomUUID().toString()).claim("role", "ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(holdId.toString()))
                .andExpect(jsonPath("$[0].amount").value(100000.00));
    }
}
