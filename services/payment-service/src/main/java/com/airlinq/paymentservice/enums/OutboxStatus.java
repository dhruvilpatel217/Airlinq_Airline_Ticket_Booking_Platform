package com.airlinq.paymentservice.enums;

public enum OutboxStatus {
    PENDING,
    DONE,
    /** Gave up after max attempts or a non-retryable error: needs a human (dead-letter). */
    DEAD
}
