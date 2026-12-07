package com.airlinq.paymentservice.exception;

import lombok.Getter;

import java.util.Map;

/** A dependency answered 409 with a business code (e.g. SEATS_UNAVAILABLE, HOLD_LOST). */
@Getter
public class DownstreamConflictException extends RuntimeException {
    private final Map<String, String> details;

    public DownstreamConflictException(String code, Map<String, String> details) {
        super(code);
        this.details = details == null ? Map.of() : details;
    }

    public String code() {
        return getMessage();
    }
}
