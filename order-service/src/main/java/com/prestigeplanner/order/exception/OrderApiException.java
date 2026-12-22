package com.prestigeplanner.order.exception;

import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

/**
 * A failure that carries its machine-readable {@code code} to the wire.
 *
 * <p>{@link OrderExceptionHandler} maps a bare {@link ResponseStatusException} by status alone,
 * so a distinguishing code would otherwise collapse to a generic per-status constant. This type
 * preserves it at whatever status the failure actually has — including one re-emitted from
 * ticket-service with that service's own status, which is not always a 409.
 */
public class OrderApiException extends ResponseStatusException {
    private final String code;
    private final java.util.Map<String, Object> fields;

    public OrderApiException(String code, HttpStatusCode status, String message) {
        this(code, status, message, null, java.util.Map.of());
    }

    public OrderApiException(String code, HttpStatusCode status, String message, Throwable cause) {
        this(code, status, message, cause, java.util.Map.of());
    }

    public OrderApiException(
            String code,
            HttpStatusCode status,
            String message,
            Throwable cause,
            java.util.Map<String, Object> fields) {
        super(status, message, cause);
        this.code = code;
        this.fields = fields == null ? java.util.Map.of() : fields;
    }

    public String getCode() {
        return code;
    }

    public java.util.Map<String, Object> getFields() {
        return fields;
    }
}
