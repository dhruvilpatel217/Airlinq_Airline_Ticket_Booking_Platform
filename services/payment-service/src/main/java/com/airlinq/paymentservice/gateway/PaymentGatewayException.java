package com.airlinq.paymentservice.gateway;

import lombok.Getter;

@Getter
public class PaymentGatewayException extends RuntimeException {
    private final boolean retryable;

    public PaymentGatewayException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }
}
