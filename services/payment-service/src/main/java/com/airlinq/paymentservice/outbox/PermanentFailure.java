package com.airlinq.paymentservice.outbox;

/** Retrying will not help (e.g. booking doesn't exist, gateway rejected the request): dead-letter it. */
public class PermanentFailure extends RuntimeException {
    public PermanentFailure(String message) {
        super(message);
    }
}
