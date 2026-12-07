package com.airlinq.paymentservice.exception;

/** HMAC did not match: the request was not produced by the payment gateway (or was tampered with). */
public class InvalidSignatureException extends RuntimeException {
    public InvalidSignatureException(String code) {
        super(code);
    }
}
