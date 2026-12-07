package com.airlinq.paymentservice.enums;

public enum OutboxEventType {
    /** Tell booking-service the money is captured. */
    CONFIRM_BOOKING,
    /** Return the money through the gateway. */
    REFUND_PAYMENT
}
