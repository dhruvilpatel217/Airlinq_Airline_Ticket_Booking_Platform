package com.airlinq.bookingservice.exception;

/**
 * Payment succeeded but the booking can not be confirmed (seats were lost after expiry, or the
 * booking was cancelled while the payment was in flight). Payment-service must refund.
 */
public class RefundRequiredException extends RuntimeException {
    public RefundRequiredException(String code) {
        super(code);
    }
}
