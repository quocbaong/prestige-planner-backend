package com.prestigeplanner.order.exception;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A 500 must leave its cause in the log: once an @ExceptionHandler handles an exception Spring logs
 * nothing, so without this the only trace of a failed order is the generic body sent to the client.
 */
@ExtendWith(OutputCaptureExtension.class)
class UnhandledExceptionLoggingTest {
    @Test
    void unexpectedExceptionIsLoggedWithItsCauseButNotSentToTheClient(CapturedOutput output) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/events/e1/registrations");
        request.addHeader("X-Correlation-Id", "corr-500");

        var response = new OrderExceptionHandler()
                .unexpected(new IllegalStateException("payment-service connection refused"), request);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().code()).isEqualTo("ORDER_INTERNAL_ERROR");
        assertThat(response.getBody().message()).isEqualTo("Internal server error");
        assertThat(response.getBody().correlationId()).isEqualTo("corr-500");
        assertThat(output).contains("Unhandled exception for POST /api/v1/events/e1/registrations")
                .contains("java.lang.IllegalStateException: payment-service connection refused");
    }

    /**
     * Bug 12: a downstream service that answered too slowly (or with a 5xx) surfaced to the attendee as
     * a 500 "Internal server error". It is a transient condition the attendee can retry, so it is a 503
     * with its own code, and the cause still reaches the log.
     */
    @Test
    void aSlowOrFailingDependencyIsARetryable503(CapturedOutput output) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/events/e1/registrations/register");
        OrderExceptionHandler handler = new OrderExceptionHandler();

        var timeout = handler.dependencyUnavailable(new org.springframework.web.client.ResourceAccessException(
                "I/O error on POST request for \"http://ticket-service:8080/api/v1/internal/tickets/fulfillment-state\": "
                        + "Read timed out"), request);
        var down = handler.dependencyUnavailable(org.springframework.web.client.HttpServerErrorException.create(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", null, null, null),
                request);

        for (var response : java.util.List.of(timeout, down)) {
            assertThat(response.getStatusCode().value()).isEqualTo(503);
            assertThat(response.getBody().code()).isEqualTo("ORDER_DEPENDENCY_UNAVAILABLE");
            assertThat(response.getBody().message()).isEqualTo("Hệ thống đang bận, vui lòng thử lại");
        }
        assertThat(output).contains("Dependency unavailable for POST /api/v1/events/e1/registrations/register")
                .contains("Read timed out");
    }
}
