package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentWriteFreezeFilter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentWriteFreezeFilterTest {
    @Test
    void freezesPaymentWritesButKeepsReadsAvailable() throws Exception {
        PaymentWriteFreezeFilter filter = new PaymentWriteFreezeFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/organizer/finance/withdrawals");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("PHASE7_PAYMENT_WRITES_FROZEN");
        assertThat(((MockFilterChain) chain).getRequest()).isNull();
    }

    @Test
    void allowsReadsWhileWritesAreFrozen() throws Exception {
        PaymentWriteFreezeFilter filter = new PaymentWriteFreezeFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/organizer/finance/overview");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(((MockFilterChain) chain).getRequest()).isNotNull();
    }
}
