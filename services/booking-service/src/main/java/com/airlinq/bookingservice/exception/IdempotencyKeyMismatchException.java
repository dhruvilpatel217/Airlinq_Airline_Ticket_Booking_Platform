package com.airlinq.bookingservice.exception;

public class IdempotencyKeyMismatchException extends RuntimeException {
    public IdempotencyKeyMismatchException() {
        super("IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST");
    }
}
