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
    @Autowired MockMvc mvc;
    @MockBean PaymentFinanceService finance;
    @MockBean PaymentReportService reports;
    @MockBean EscrowService escrow;
    @MockBean WithdrawalProofService proofs;
    @MockBean JwtDecoder jwtDecoder;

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
