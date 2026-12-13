package com.airlinq.paymentservice.outbox;

public class PermanentFailure extends RuntimeException {
    public PermanentFailure(String message) {
        super(message);
    }
}
