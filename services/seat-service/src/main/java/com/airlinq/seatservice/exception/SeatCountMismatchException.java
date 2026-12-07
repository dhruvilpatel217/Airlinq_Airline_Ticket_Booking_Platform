package com.airlinq.seatservice.exception;

import lombok.Getter;

import java.util.Map;

/** The seat layout does not match the aircraft cabin capacities registered in airline-service. */
@Getter
public class SeatCountMismatchException extends RuntimeException {
    /** cabinClass -> "expected X, layout has Y" */
    private final Map<String, String> mismatches;

    public SeatCountMismatchException(Map<String, String> mismatches) {
        super("SEAT_COUNT_MISMATCH");
        this.mismatches = mismatches;
    }
}
