package com.prestigeplanner.event.exception;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spring's own web errors already carry their status, but the catch-all handler turned them into
 * 500 "Internal server error" with an ERROR log line: a PATCH on a POST-only route, or a path that
 * does not exist, is the caller's mistake.
 */
class MethodNotAllowedTest {
    @RestController
    static class Endpoint {
        @PostMapping("/api/v1/admin/events/{id}/approve")
        void approve() {
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Endpoint())
            .setControllerAdvice(new EventExceptionHandler()).build();

    @Test
    void aWrongHttpMethodIsA405NamingTheAllowedMethod() throws Exception {
        mvc.perform(patch("/api/v1/admin/events/e1/approve"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.code").value("EVENT_METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.message", containsString("PATCH")));
    }

    @Test
    void aPathThatDoesNotExistIsA404() throws Exception {
        mvc.perform(get("/api/v1/admin/events/e1/no-such-path"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
    }
}
