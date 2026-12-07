package com.airlinq.paymentservice.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Local stand-in for Razorpay so the full booking -> payment flow can be run without an account.
 * It uses the SAME signature scheme as Razorpay (HMAC-SHA256), so the verification code path is
 * identical; only the secrets are fixed, public values. Never enable this in production.
 */
@Component
@ConditionalOnProperty(prefix = "payment", name = "gateway", havingValue = "fake", matchIfMissing = true)
public class FakeGateway implements PaymentGateway {
    public static final String KEY_SECRET = "fake_key_secret";
    public static final String WEBHOOK_SECRET = "fake_webhook_secret";
    private static final Logger log = LoggerFactory.getLogger(FakeGateway.class);

    public FakeGateway() {
        log.warn("FAKE payment gateway is active (payment.gateway=fake). Do not use in production.");
    }

    @Override
    public String name() {
        return "FAKE";
    }

    @Override
    public String publicKeyId() {
        return "rzp_fake_key";
    }

    @Override
    public GatewayOrder createOrder(long amountMinor, String currency, String receipt) {
        return new GatewayOrder("order_fake_" + shortId());
    }

    @Override
    public boolean isValidPaymentSignature(String orderId, String paymentId, String signature) {
        return HmacSigner.matches(KEY_SECRET, (orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8), signature);
    }

    @Override
    public boolean isValidWebhookSignature(byte[] rawBody, String signature) {
        return HmacSigner.matches(WEBHOOK_SECRET, rawBody, signature);
    }

    @Override
    public GatewayRefund refund(String gatewayPaymentId, long amountMinor, String receipt) {
        return new GatewayRefund("rfnd_fake_" + shortId(), true);
    }

    /** What Razorpay's browser checkout would hand back after a successful payment. */
    public CheckoutResult simulateCheckout(String orderId) {
        String paymentId = "pay_fake_" + shortId();
        String signature = HmacSigner.hmacSha256Hex(KEY_SECRET, (orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8));
        return new CheckoutResult(orderId, paymentId, signature);
    }

    public record CheckoutResult(String razorpayOrderId, String razorpayPaymentId, String razorpaySignature) {
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 14);
    }
}
