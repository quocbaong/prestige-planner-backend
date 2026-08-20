package com.eventhub.phase0;

import com.eventhub.security.Phase5EventWriteFreezeFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class Phase5EventWriteFreezeFilterTest {
    @Test void blocksEventWritesAndLegacyGetAcceptDuringFinalDelta() throws Exception {
        var filter=new Phase5EventWriteFreezeFilter(false);var chain=mock(jakarta.servlet.FilterChain.class);
        var write=new MockHttpServletRequest("PATCH","/api/v1/organizer/events/00000000-0000-0000-0000-000000000001/publish");var response=new MockHttpServletResponse();
        filter.doFilter(write,response,chain);assertThat(response.getStatus()).isEqualTo(503);assertThat(response.getContentAsString()).contains("PHASE5_LEGACY_EVENT_WRITES_FROZEN");verifyNoInteractions(chain);
        var accept=new MockHttpServletRequest("GET","/api/v1/invitations/token/accept");var acceptResponse=new MockHttpServletResponse();
        filter.doFilter(accept,acceptResponse,chain);assertThat(acceptResponse.getStatus()).isEqualTo(503);
    }

    @Test void permitsReadsCompatibilityCommandAndRollbackWrites() throws Exception {
        var frozen=new Phase5EventWriteFreezeFilter(false);var chain=mock(jakarta.servlet.FilterChain.class);
        var read=new MockHttpServletRequest("GET","/api/v1/events");var response=new MockHttpServletResponse();frozen.doFilter(read,response,chain);verify(chain).doFilter(read,response);
        var internal=new MockHttpServletRequest("POST","/api/v1/internal/event-compatibility/events/id/ensure-default-ticket");frozen.doFilter(internal,new MockHttpServletResponse(),chain);verify(chain).doFilter(eq(internal),any());
        var enabled=new Phase5EventWriteFreezeFilter(true);var write=new MockHttpServletRequest("POST","/api/v1/organizer/events");enabled.doFilter(write,new MockHttpServletResponse(),chain);verify(chain).doFilter(eq(write),any());
    }
}
