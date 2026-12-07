package com.airlinq.paymentservice.gateway;

import com.airlinq.paymentservice.config.PaymentProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * Razorpay adapter over its REST API (no SDK): orders, refunds, and signature checks.
 * Test-mode keys (rzp_test_...) work exactly like live keys, without moving real money.
 */
@Component
@ConditionalOnProperty(prefix = "payment", name = "gateway", havingValue = "razorpay")
public class RazorpayGateway implements PaymentGateway {
    private final PaymentProperties.Razorpay config;
    private final RestClient http;

    public RazorpayGateway(PaymentProperties properties) {
        this.config = properties.razorpay();
        String basic = Base64.getEncoder().encodeToString(
                (config.keyId() + ":" + config.keySecret()).getBytes(StandardCharsets.UTF_8));
        this.http = RestClient.builder()
                .baseUrl(config.baseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Basic " + basic)
                .build();
    }

    @Override
    public String name() {
        return "RAZORPAY";
    }

    @Override
    public String publicKeyId() {
        return config.keyId();
    }

    @Override
    public GatewayOrder createOrder(long amountMinor, String currency, String receipt) {
        requireConfigured();
        Map<?, ?> order = call(() -> http.post().uri("/orders").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", amountMinor, "currency", currency, "receipt", receipt, "payment_capture", 1))
                .retrieve().body(Map.class));
        return new GatewayOrder(String.valueOf(order.get("id")));
    }

    @Override
    public boolean isValidPaymentSignature(String orderId, String paymentId, String signature) {
        return HmacSigner.matches(config.keySecret(), (orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8), signature);
    }

    @Override
    public boolean isValidWebhookSignature(byte[] rawBody, String signature) {
        return HmacSigner.matches(config.webhookSecret(), rawBody, signature);
    }

    @Override
    public GatewayRefund refund(String gatewayPaymentId, long amountMinor, String receipt) {
        requireConfigured();
        try {
            Map<?, ?> refund = http.post().uri("/payments/{id}/refund", gatewayPaymentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("amount", amountMinor, "speed", "normal", "receipt", receipt))
                    .retrieve().body(Map.class);
            return new GatewayRefund(String.valueOf(refund.get("id")), "processed".equals(refund.get("status")));
        } catch (RestClientResponseException rejected) {
            // A retry after a lost response: Razorpay says it's already refunded. That's success.
            if (rejected.getStatusCode().is4xxClientError()
                    && rejected.getResponseBodyAsString().toLowerCase().contains("refunded")) {
                return new GatewayRefund(null, true);
            }
            throw translate(rejected);
        } catch (ResourceAccessException network) {
            throw new PaymentGatewayException("RAZORPAY_UNREACHABLE", true);
        }
    }

    private Map<?, ?> call(java.util.function.Supplier<Map<?, ?>> request) {
        try {
            return request.get();
        } catch (RestClientResponseException rejected) {
            throw translate(rejected);
        } catch (ResourceAccessException network) {
            throw new PaymentGatewayException("RAZORPAY_UNREACHABLE", true);
        }
    }

    private static PaymentGatewayException translate(RestClientResponseException rejected) {
        boolean retryable = rejected.getStatusCode().is5xxServerError() || rejected.getStatusCode().value() == 429;
        return new PaymentGatewayException("RAZORPAY_ERROR_" + rejected.getStatusCode().value(), retryable);
    }

    private void requireConfigured() {
        if (config.keyId().isBlank() || config.keySecret().isBlank()) {
            throw new PaymentGatewayException("PAYMENT_GATEWAY_NOT_CONFIGURED", false);
        }
    }
}
