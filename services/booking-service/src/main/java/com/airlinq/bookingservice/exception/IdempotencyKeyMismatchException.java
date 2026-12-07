package com.airlinq.bookingservice.exception;

/** The Idempotency-Key was already used by this user for a DIFFERENT request body (422). */
public class IdempotencyKeyMismatchException extends RuntimeException {
    public IdempotencyKeyMismatchException() {
        super("IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST");
    }
}
