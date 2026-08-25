package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;

import jakarta.servlet.FilterChain;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TicketWriteFreezeFilterTest {
    @Test
    void frozenTicketMutationReturns503AndDoesNotReachController() throws Exception {
        TicketWriteFreezeFilter filter = new TicketWriteFreezeFilter(false);
        MockHttpServletRequest request =
                new MockHttpServletRequest(
                        "POST",
                        "/api/v1/organizer/events/00000000-0000-0000-0000-000000000001/ticket-types");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] called = {false};
        FilterChain chain = (req, res) -> called[0] = true;

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("PHASE6_TICKET_WRITES_FROZEN");
        assertThat(called[0]).isFalse();
    }

    @Test
    void frozenTicketReadStillReachesController() throws Exception {
        TicketWriteFreezeFilter filter = new TicketWriteFreezeFilter(false);
        MockHttpServletRequest request =
                new MockHttpServletRequest(
                        "GET",
                        "/api/v1/organizer/events/00000000-0000-0000-0000-000000000001/ticket-types");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] called = {false};

        filter.doFilter(request, response, (req, res) -> called[0] = true);

        assertThat(called[0]).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void frozenRepairIssueReturns503AndDoesNotReachController() throws Exception {
        TicketWriteFreezeFilter filter = new TicketWriteFreezeFilter(false);
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/api/v1/internal/tickets/repair-issue");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] called = {false};

        filter.doFilter(request, response, (req, res) -> called[0] = true);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("PHASE6_TICKET_WRITES_FROZEN");
        assertThat(called[0]).isFalse();
    }
}
