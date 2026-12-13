package com.airlinq.paymentservice.exception;

public class InvalidSignatureException extends RuntimeException {
    public InvalidSignatureException(String code) {
        super(code);
    }
}
