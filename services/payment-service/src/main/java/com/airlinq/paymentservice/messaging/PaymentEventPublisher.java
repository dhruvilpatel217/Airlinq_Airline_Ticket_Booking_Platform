package com.airlinq.paymentservice.messaging;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.messaging.event.PaymentEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class PaymentEventPublisher {
    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final Clock clock;
    private final String topic;

    public PaymentEventPublisher(KafkaTemplate<String, String> kafka, JsonMapper json, Clock clock,
                                 @Value("${kafka.topics.payment-events}") String topic) {
        this.kafka = kafka;
        this.json = json;
        this.clock = clock;
        this.topic = topic;
    }

    public void publish(OutboxEventType type, Payment payment, Instant occurredAt) {
        PaymentEvent event = PaymentEvent.builder()
                .eventId(type.name() + ":" + payment.getPaymentRef())
                .eventType(type.name())
                .occurredAt(occurredAt != null ? occurredAt : clock.instant())
                .bookingRef(payment.getBookingRef())
                .paymentRef(payment.getPaymentRef())
                .userId(payment.getUserId())
                .amount(payment.getAmount())
                .currency(payment.getCurrency())
                .refundId(type == OutboxEventType.PAYMENT_REFUNDED ? payment.getRefundId() : null)
                .build();
        send(payment.getBookingRef(), json.writeValueAsString(event));
    }

    private void send(String key, String value) {
        try {
            kafka.send(topic, key, value).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("PAYMENT_EVENT_PUBLISH_INTERRUPTED", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            throw new IllegalStateException("PAYMENT_EVENT_PUBLISH_FAILED: " + cause, failure);
        }
    }
}
