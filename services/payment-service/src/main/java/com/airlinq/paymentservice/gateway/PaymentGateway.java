package com.airlinq.paymentservice.gateway;

import lombok.AllArgsConstructor;
import lombok.Getter;

public interface PaymentGateway {
    String name();

    String publicKeyId();

    GatewayOrder createOrder(long amountMinor, String currency, String receipt);

    boolean isValidPaymentSignature(String orderId, String paymentId, String signature);

    boolean isValidWebhookSignature(byte[] rawBody, String signature);

    GatewayRefund refund(String gatewayPaymentId, long amountMinor, String receipt);

    @Getter
    @AllArgsConstructor
    class GatewayOrder {
        private final String orderId;
    }

    @Getter
    @AllArgsConstructor
    class GatewayRefund {
        private final String refundId;
        private final boolean processed;
    }
}
