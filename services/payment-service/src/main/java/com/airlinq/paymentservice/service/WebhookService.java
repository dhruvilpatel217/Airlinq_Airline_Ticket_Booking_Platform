package com.airlinq.paymentservice.service;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.entity.ProcessedWebhookEvent;
import com.airlinq.paymentservice.exception.InvalidSignatureException;
import com.airlinq.paymentservice.gateway.HmacSigner;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.repository.PaymentRepository;
import com.airlinq.paymentservice.repository.ProcessedWebhookEventRepository;
import com.airlinq.paymentservice.service.impl.PaymentServiceImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;

/**
 * Razorpay webhooks: the SOURCE OF TRUTH for money movement. The browser callback (/verify) is
 * only a fast path; if the user closes the tab after paying, the webhook still captures the
 * payment and confirms the booking.
 *
 * 1. Verify HMAC over the RAW body (re-serialised JSON would not match byte for byte).
 * 2. Skip already-processed event ids (Razorpay delivers at-least-once).
 * 3. Apply the event through the same idempotent transitions as the checkout path.
 * 4. Record the event id only after it was applied, so a crash mid-way leads to a redelivery
 *    that is processed again, never to a lost event.
 */
@Service
public class WebhookService {
    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PaymentGateway gateway;
    private final PaymentRepository payments;
    private final ProcessedWebhookEventRepository processedEvents;
    private final PaymentServiceImpl paymentService;
    private final PaymentStateStore stateStore;
    private final Clock clock;

    public WebhookService(PaymentGateway gateway, PaymentRepository payments, ProcessedWebhookEventRepository processedEvents,
                          PaymentServiceImpl paymentService, PaymentStateStore stateStore, Clock clock) {
        this.gateway = gateway;
        this.payments = payments;
        this.processedEvents = processedEvents;
        this.paymentService = paymentService;
        this.stateStore = stateStore;
        this.clock = clock;
    }

    /** @return false if the event was a duplicate delivery and was skipped */
    public boolean handle(byte[] rawBody, String signature, String eventIdHeader) {
        if (!gateway.isValidWebhookSignature(rawBody, signature)) throw new InvalidSignatureException("INVALID_WEBHOOK_SIGNATURE");

        String eventId = eventIdHeader != null && !eventIdHeader.isBlank()
                ? eventIdHeader : "sha256:" + HmacSigner.hmacSha256Hex("webhook-dedupe", rawBody).substring(0, 40);
        if (processedEvents.existsById(eventId)) return false;

        JsonNode root = JSON.readTree(rawBody);
        String event = root.path("event").asString("");
        switch (event) {
            case "payment.captured" -> onCaptured(root.path("payload").path("payment").path("entity"));
            case "payment.failed" -> onFailed(root.path("payload").path("payment").path("entity"));
            case "refund.processed" -> onRefundProcessed(root.path("payload").path("refund").path("entity"));
            default -> log.info("Ignoring webhook event type '{}'", event);
        }
        try {
            processedEvents.save(new ProcessedWebhookEvent(eventId, event.isEmpty() ? "unknown" : event, clock.instant()));
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            // the same event was processed in parallel; handlers are idempotent, nothing to do
        }
        return true;
    }

    private void onCaptured(JsonNode paymentEntity) {
        String orderId = paymentEntity.path("order_id").asString("");
        String gatewayPaymentId = paymentEntity.path("id").asString("");
        payments.findByGatewayOrderId(orderId).ifPresentOrElse(
                payment -> paymentService.capture(payment, gatewayPaymentId),
                () -> log.warn("payment.captured for unknown order {}", orderId));
    }

    private void onFailed(JsonNode paymentEntity) {
        String orderId = paymentEntity.path("order_id").asString("");
        String reason = paymentEntity.path("error_description").asString("PAYMENT_FAILED");
        payments.findByGatewayOrderId(orderId).map(Payment::getId)
                .ifPresent(id -> stateStore.markFailed(id, reason.length() > 80 ? reason.substring(0, 80) : reason));
    }

    private void onRefundProcessed(JsonNode refundEntity) {
        String gatewayPaymentId = refundEntity.path("payment_id").asString("");
        String refundId = refundEntity.path("id").asString(null);
        payments.findByGatewayPaymentId(gatewayPaymentId).map(Payment::getId)
                .ifPresent(id -> stateStore.markRefunded(id, refundId));
    }
}
