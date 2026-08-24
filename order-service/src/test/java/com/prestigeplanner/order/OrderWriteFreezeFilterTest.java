package com.prestigeplanner.order;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class OrderWriteFreezeFilterTest {
    @Test
    void frozenOrderMutationReturns503AndDoesNotReachController() throws Exception {
        OrderWriteFreezeFilter filter = new OrderWriteFreezeFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("POST",
                "/api/v1/events/00000000-0000-0000-0000-000000000001/registrations/register");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] called = {false};
        FilterChain chain = (req, res) -> called[0] = true;

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("PHASE6_ORDER_WRITES_FROZEN");
        assertThat(called[0]).isFalse();
    }

    @Test
    void frozenOrderReadStillReachesController() throws Exception {
        OrderWriteFreezeFilter filter = new OrderWriteFreezeFilter(false);
        MockHttpServletRequest request = new MockHttpServletRequest("GET",
                "/api/v1/attendee/registrations");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] called = {false};

        filter.doFilter(request, response, (req, res) -> called[0] = true);

        assertThat(called[0]).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }
}