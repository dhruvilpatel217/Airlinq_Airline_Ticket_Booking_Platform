package com.airlinq.paymentservice.gateway;

/**
 * Port to an external payment provider (hexagonal "port/adapter"). Razorpay is one adapter;
 * Stripe or a local fake are others. Business code never sees provider-specific types.
 */
public interface PaymentGateway {
    String name();

    /** Public key the browser checkout needs (never the secret). */
    String publicKeyId();

    GatewayOrder createOrder(long amountMinor, String currency, String receipt);

    /** Checkout callback: signature = HMAC_SHA256(orderId + "|" + paymentId, keySecret). */
    boolean isValidPaymentSignature(String orderId, String paymentId, String signature);

    /** Webhook: signature = HMAC_SHA256(raw request body, webhookSecret). */
    boolean isValidWebhookSignature(byte[] rawBody, String signature);

    /** Must be safe to call twice for the same payment (a retry after a lost response). */
    GatewayRefund refund(String gatewayPaymentId, long amountMinor, String receipt);

    record GatewayOrder(String orderId) {
    }

    /** @param processed false = accepted but settles later (a refund.processed webhook follows) */
    record GatewayRefund(String refundId, boolean processed) {
    }
}
