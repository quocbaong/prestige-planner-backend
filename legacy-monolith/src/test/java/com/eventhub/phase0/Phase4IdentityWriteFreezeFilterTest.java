package com.eventhub.phase0;

import com.eventhub.security.Phase4IdentityWriteFreezeFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class Phase4IdentityWriteFreezeFilterTest {
    @Test void blocksLegacyIdentityWritesAfterCutover() throws Exception {
        var filter = new Phase4IdentityWriteFreezeFilter(false);
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        var response = new MockHttpServletResponse();
        var chain = mock(jakarta.servlet.FilterChain.class);
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("PHASE4_LEGACY_WRITES_FROZEN");
        verifyNoInteractions(chain);
    }

    @Test void permitsRollbackWritesAndUnownedRoutes() throws Exception {
        var enabled = new Phase4IdentityWriteFreezeFilter(true);
        var chain = mock(jakarta.servlet.FilterChain.class);
        var response = new MockHttpServletResponse();
        var auth = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        enabled.doFilter(auth, response, chain);
        verify(chain).doFilter(auth, response);

        var frozen = new Phase4IdentityWriteFreezeFilter(false);
        var eventChain = mock(jakarta.servlet.FilterChain.class);
        var eventResponse = new MockHttpServletResponse();
        var event = new MockHttpServletRequest("POST", "/api/v1/events");
        frozen.doFilter(event, eventResponse, eventChain);
        verify(eventChain).doFilter(event, eventResponse);
    }
}