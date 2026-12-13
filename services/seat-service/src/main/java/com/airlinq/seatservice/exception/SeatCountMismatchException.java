package com.airlinq.seatservice.exception;

import lombok.Getter;

import java.util.Map;

@Getter
public class SeatCountMismatchException extends RuntimeException {
    private final Map<String, String> mismatches;

    public SeatCountMismatchException(Map<String, String> mismatches) {
        super("SEAT_COUNT_MISMATCH");
        this.mismatches = mismatches;
    }
}
