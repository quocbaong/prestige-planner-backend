package com.prestigeplanner.ticket.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * A 409 that carries its machine-readable {@code code} to the wire.
 *
 * <p>A plain {@link ResponseStatusException} collapses every conflict to the constant
 * {@code TICKET_CONFLICT} in {@link TicketExceptionHandler}, so a consumer such as
 * order-service cannot tell "not enough tickets" apart from "issuance payload
 * mismatch". Carrying the code on the exception keeps it in the body's {@code code}
 * field, where it can be read and re-emitted.
 */
public class TicketConflictException extends ResponseStatusException {
    private final String code;

    public TicketConflictException(String code, String message) {
        super(HttpStatus.CONFLICT, message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
