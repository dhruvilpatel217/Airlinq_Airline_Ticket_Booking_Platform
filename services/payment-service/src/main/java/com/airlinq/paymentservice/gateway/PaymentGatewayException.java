package com.airlinq.paymentservice.gateway;

import lombok.Getter;

/** @param retryable true for network errors / 5xx (try again later), false for a definitive rejection */
@Getter
public class PaymentGatewayException extends RuntimeException {
    private final boolean retryable;

    public PaymentGatewayException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }
}
