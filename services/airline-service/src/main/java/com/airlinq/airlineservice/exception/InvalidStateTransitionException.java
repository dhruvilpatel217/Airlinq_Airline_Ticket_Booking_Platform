package com.airlinq.airlineservice.exception;

import com.airlinq.airlineservice.enums.AirlineStatus;

public class InvalidStateTransitionException extends RuntimeException {

    public InvalidStateTransitionException(AirlineStatus from, AirlineStatus to) {
        super("Cannot transition airline from " + from + " to " + to);
    }
}
