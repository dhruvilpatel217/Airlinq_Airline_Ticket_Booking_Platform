package com.airlinq.paymentservice.enums;

/** What booking-service did with a captured payment. */
public enum BookingOutcome {
    /** Not captured yet, or confirmation still being delivered by the outbox. */
    PENDING,
    CONFIRMED,
    /** Booking could not take the money (expired and seats gone, cancelled, ...): refund issued. */
    REJECTED
}
