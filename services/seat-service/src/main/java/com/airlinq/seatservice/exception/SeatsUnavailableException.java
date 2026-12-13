package com.airlinq.seatservice.exception;

import lombok.Getter;

import java.util.Map;

@Getter
public class SeatsUnavailableException extends RuntimeException {
    private final Map<String, String> unavailableSeats;

    public SeatsUnavailableException(Map<String, String> unavailableSeats) {
        super("SEATS_UNAVAILABLE");
        this.unavailableSeats = unavailableSeats;
    }
}
