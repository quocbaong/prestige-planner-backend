package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PaymentServiceTokenFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentServiceTokenFilterTest {
    @Test
    void protectsInternalProviderRoutes() throws Exception {
        PaymentServiceTokenFilter filter = new PaymentServiceTokenFilter("expected");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/internal/payments/authorize");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void acceptsTheConfiguredServiceToken() throws Exception {
        PaymentServiceTokenFilter filter = new PaymentServiceTokenFilter("expected");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/internal/payments/authorize");
        request.addHeader("X-Service-Token", "expected");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
    }
}
