package com.airlinq.seatservice.exception;

/**
 * Confirm failed: at least one seat is no longer held by this hold (it expired and someone
 * else took it). Nothing was confirmed. Booking-service must re-hold or refund.
 */
public class HoldLostException extends RuntimeException {
    public HoldLostException() {
        super("HOLD_LOST");
    }
}
