package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.*;
import com.prestigeplanner.payment.controller.VendorFinanceController;
import com.prestigeplanner.payment.dto.response.*;
import com.prestigeplanner.payment.service.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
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
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(VendorFinanceController.class)
@Import({PaymentSecurityConfig.class, PaymentServiceTokenFilter.class})
@TestPropertySource(properties = {"prestigeplanner.payment.persistence-enabled=true", "prestigeplanner.payment.service-token=test-token"})
class VendorFinanceContractTest {
    @Autowired MockMvc mvc;
    @MockBean VendorFinanceService finance;
    @MockBean WithdrawalProofService proofs;
    @MockBean JwtDecoder decoder;
    final UUID vendor = UUID.randomUUID();
    final String body = "{\"amount\":1000,\"bankName\":\"Bank\",\"bankAccount\":\"123\",\"accountOwner\":\"Owner\"}";
    org.springframework.test.web.servlet.request.RequestPostProcessor as(String role) {
        return jwt().jwt(j -> j.subject(vendor.toString())).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }
    @ParameterizedTest @ValueSource(strings={"ORGANIZER", "ATTENDEE"})
    void otherRolesCannotUseAnyVendorRoute(String role) throws Exception {
        for (String path : List.of("overview", "transactions", "withdrawals", "withdrawals/"+UUID.randomUUID()+"/proof"))
            mvc.perform(get("/api/v1/vendor/finance/"+path).with(as(role))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/vendor/finance/withdrawals").with(as(role)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        verifyNoInteractions(finance, proofs);
    }
    @Test void vendorReadsOwnFinance() throws Exception {
        when(finance.overview(vendor)).thenReturn(new FinanceOverviewResponse(BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ZERO,
                new BigDecimal("9"), new BigDecimal("9"), BigDecimal.ZERO));
        mvc.perform(get("/api/v1/vendor/finance/overview").with(as("VENDOR"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.availableBalance").value(9));
        mvc.perform(get("/api/v1/vendor/finance/transactions").with(as("VENDOR"))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/vendor/finance/withdrawals").with(as("VENDOR"))).andExpect(status().isOk());
        verify(finance).transactions(vendor);
        verify(finance).withdrawals(vendor);
    }
    @Test void withdrawalReturns201AndPayee() throws Exception {
        when(finance.createWithdrawal(eq(vendor), any())).thenReturn(WithdrawalResponse.builder().payeeType("VENDOR").payeeId(vendor).build());
        mvc.perform(post("/api/v1/vendor/finance/withdrawals").with(as("VENDOR")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.payeeType").value("VENDOR"))
                .andExpect(jsonPath("$.payeeId").value(vendor.toString()));
    }
    @Test void insufficientBalanceReturns400() throws Exception {
        when(finance.createWithdrawal(eq(vendor), any())).thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "S\u1ed1 d\u01b0 kh\u00f4ng \u0111\u1ee7"));
        mvc.perform(post("/api/v1/vendor/finance/withdrawals").with(as("VENDOR")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }
    @Test void proofUsesAuthenticatedOwnerAndVendorType() throws Exception {
        UUID id = UUID.randomUUID();
        when(proofs.get(id,vendor,"VENDOR")).thenReturn(new WithdrawalProofService.Proof("application/pdf", new byte[]{1}));
        mvc.perform(get("/api/v1/vendor/finance/withdrawals/"+id+"/proof").with(as("VENDOR")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"));
        verify(proofs).get(id,vendor,"VENDOR");
        when(proofs.get(id,vendor,"VENDOR")).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        mvc.perform(get("/api/v1/vendor/finance/withdrawals/"+id+"/proof").with(as("VENDOR"))).andExpect(status().isNotFound());
    }
}
