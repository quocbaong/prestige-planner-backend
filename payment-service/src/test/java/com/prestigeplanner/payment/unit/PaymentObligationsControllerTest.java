package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentServiceTokenFilter;
import com.prestigeplanner.payment.controller.PaymentObligationsController;
import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import com.prestigeplanner.payment.repository.EscrowHoldRepository;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.service.PaymentObligationsService;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaymentObligationsControllerTest {
    private final UUID organizerId = UUID.randomUUID();
    private final OrganizerFinanceBalanceRepository balances = mock(OrganizerFinanceBalanceRepository.class);
    private final WithdrawalRepository withdrawals = mock(WithdrawalRepository.class);
    private final EscrowHoldRepository holds = mock(EscrowHoldRepository.class);
    private final com.prestigeplanner.payment.service.JournalService journal = mock(com.prestigeplanner.payment.service.JournalService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var service = new PaymentObligationsService(balances, withdrawals, holds, journal);
        mvc = MockMvcBuilders.standaloneSetup(new PaymentObligationsController(service))
                .addFilters(new PaymentServiceTokenFilter("expected")).build();
    }

    private org.springframework.test.web.servlet.ResultActions request() throws Exception {
        return mvc.perform(get("/api/v1/internal/finance/obligations")
                .param("organizerId", organizerId.toString()).header("X-Service-Token", "expected"));
    }

    @Test
    void positiveBalanceBlocks() throws Exception {
        when(balances.findByOrganizer(organizerId)).thenReturn(Optional.of(
                OrganizerFinanceBalance.builder().availableBalance(new BigDecimal("0.01")).build()));
        request().andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers.length()").value(1))
                .andExpect(jsonPath("$.blockers[0].source").value("payment-service"))
                .andExpect(jsonPath("$.blockers[0].code").value("POSITIVE_BALANCE"))
                .andExpect(jsonPath("$.blockers[0].message").value("S\u1ed1 d\u01b0 kh\u1ea3 d\u1ee5ng c\u00f2n l\u1edbn h\u01a1n 0"))
                .andExpect(jsonPath("$.blockers[0].count").value(1));
    }

    @Test
    void openWithdrawalsBlock() throws Exception {
        when(withdrawals.countOpenObligations(organizerId)).thenReturn(2L);
        request().andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers.length()").value(1))
                .andExpect(jsonPath("$.blockers[0].code").value("PENDING_WITHDRAWAL"))
                .andExpect(jsonPath("$.blockers[0].message").value("C\u00f2n y\u00eau c\u1ea7u r\u00fat ti\u1ec1n ch\u01b0a \u0111\u01b0\u1ee3c x\u1eed l\u00fd"))
                .andExpect(jsonPath("$.blockers[0].count").value(2));
    }

    @Test
    void escrowHoldsBlock() throws Exception {
        when(holds.countOpenObligations(organizerId)).thenReturn(3L);
        request().andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers.length()").value(1))
                .andExpect(jsonPath("$.blockers[0].code").value("ESCROW_HELD"))
                .andExpect(jsonPath("$.blockers[0].message").value("C\u00f2n ti\u1ec1n \u0111ang \u0111\u01b0\u1ee3c gi\u1eef k\u00fd qu\u1ef9"))
                .andExpect(jsonPath("$.blockers[0].count").value(3));
    }

    @Test
    void noObligationsIsClear() throws Exception {
        when(balances.findByOrganizer(organizerId)).thenReturn(Optional.of(
                OrganizerFinanceBalance.builder().availableBalance(BigDecimal.ZERO).build()));
        request().andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(true))
                .andExpect(jsonPath("$.blockers.length()").value(0));
    }

    @Test
    void missingOrWrongTokenIsForbidden() throws Exception {
        var path = "/api/v1/internal/finance/obligations";
        mvc.perform(get(path).param("organizerId", organizerId.toString())).andExpect(status().isForbidden());
        mvc.perform(get(path).param("organizerId", organizerId.toString())
                .header("X-Service-Token", "wrong")).andExpect(status().isForbidden());
        verifyNoInteractions(balances, withdrawals, holds);
    }

    @Test
    void vendorObligationsAcceptUserAndRoleAndRequireToken() throws Exception {
        when(journal.vendorPayable(organizerId)).thenReturn(BigDecimal.ONE);
        when(withdrawals.countVendorOpenObligations(organizerId)).thenReturn(2L);
        when(holds.countVendorOpenObligations(organizerId)).thenReturn(3L);
        mvc.perform(get("/api/v1/internal/finance/obligations").param("userId", organizerId.toString())
                .param("role", "VENDOR").header("X-Service-Token", "expected"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clear").value(false))
                .andExpect(jsonPath("$.blockers.length()").value(3));
        mvc.perform(get("/api/v1/internal/finance/obligations").param("userId", organizerId.toString())
                .param("role", "VENDOR")).andExpect(status().isForbidden());
        verifyNoInteractions(balances);
    }

    @Test
    void invalidObligationParametersReturn400() throws Exception {
        mvc.perform(get("/api/v1/internal/finance/obligations").header("X-Service-Token", "expected"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/internal/finance/obligations").param("userId", organizerId.toString())
                .param("role", "ATTENDEE").header("X-Service-Token", "expected"))
                .andExpect(status().isBadRequest());
    }
}
