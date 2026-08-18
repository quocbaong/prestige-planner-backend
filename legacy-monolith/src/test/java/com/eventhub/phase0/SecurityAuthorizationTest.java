package com.eventhub.phase0;

import com.eventhub.config.SecurityConfig;
import com.eventhub.security.JwtAccessDeniedHandler;
import com.eventhub.security.JwtAuthenticationEntryPoint;
import com.eventhub.security.JwtAuthenticationFilter;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig
@WebAppConfiguration
@ContextConfiguration(classes = SecurityAuthorizationTest.TestConfig.class)
class SecurityAuthorizationTest {
    @Autowired MockMvc mvc;
    @Autowired JwtAuthenticationFilter jwtAuthenticationFilter;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        doAnswer(invocation -> {
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(), any(), any());
    }

    @Test
    void organizerRouteRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/v1/organizer/phase0-probe"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "ATTENDEE")
    void attendeeCannotAccessOrganizerRoute() throws Exception {
        mvc.perform(get("/api/v1/organizer/phase0-probe").with(user("attendee").roles("ATTENDEE")))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ORGANIZER")
    void organizerCanAccessOrganizerRoute() throws Exception {
        mvc.perform(get("/api/v1/organizer/phase0-probe").with(user("organizer").roles("ORGANIZER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value("ok"));
    }

    @Test
    void actuatorReadinessIsAvailableToContainerHealthcheck() throws Exception {
        mvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value("ok"));
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, ProbeController.class})
    static class TestConfig {
        @Bean JwtAuthenticationFilter jwtAuthenticationFilter() { return org.mockito.Mockito.mock(JwtAuthenticationFilter.class); }
        @Bean JwtAuthenticationEntryPoint unauthorizedHandler(com.fasterxml.jackson.databind.ObjectMapper mapper) { return new JwtAuthenticationEntryPoint(mapper); }
        @Bean JwtAccessDeniedHandler accessDeniedHandler(com.fasterxml.jackson.databind.ObjectMapper mapper) { return new JwtAccessDeniedHandler(mapper); }
        @Bean com.fasterxml.jackson.databind.ObjectMapper objectMapper() { return new com.fasterxml.jackson.databind.ObjectMapper(); }
        @Bean FilterChainProxy springSecurityFilterChain(SecurityFilterChain chain) { return new FilterChainProxy(chain); }
        @Bean MockMvc mockMvc(org.springframework.web.context.WebApplicationContext context, FilterChainProxy proxy) {
            return org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
                    .addFilters(proxy).build();
        }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/api/v1/organizer/phase0-probe")
        String probe() { return "ok"; }

        @GetMapping("/actuator/health/readiness")
        String readiness() { return "ok"; }
    }
}
