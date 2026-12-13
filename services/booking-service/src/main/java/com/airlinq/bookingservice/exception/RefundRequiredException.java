package com.airlinq.bookingservice.exception;

public class RefundRequiredException extends RuntimeException {
    public RefundRequiredException(String code) {
        super(code);
    }
}
