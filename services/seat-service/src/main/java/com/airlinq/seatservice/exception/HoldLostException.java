package com.airlinq.seatservice.exception;

public class HoldLostException extends RuntimeException {
    public HoldLostException() {
        super("HOLD_LOST");
    }
}
