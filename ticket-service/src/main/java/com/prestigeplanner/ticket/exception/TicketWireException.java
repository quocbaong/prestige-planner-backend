package com.prestigeplanner.ticket.exception;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class TicketWireException extends ResponseStatusException {
    private final String code;
    public TicketWireException(HttpStatus status, String code, String message) {
        super(status, message); this.code = code;
    }
    public String getCode() { return code; }
    public Map<String, Object> getFields() { return Map.of(); }
}
