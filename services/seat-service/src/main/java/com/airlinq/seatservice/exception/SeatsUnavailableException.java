package com.airlinq.seatservice.exception;

import lombok.Getter;

import java.util.Map;

/** At least one requested seat could not be held; nothing was held (all-or-nothing). */
@Getter
public class SeatsUnavailableException extends RuntimeException {
    /** seatInstanceId -> current status (or NOT_FOUND), so the client can re-render the map. */
    private final Map<String, String> unavailableSeats;

    public SeatsUnavailableException(Map<String, String> unavailableSeats) {
        super("SEATS_UNAVAILABLE");
        this.unavailableSeats = unavailableSeats;
    }
}
