package com.airlinq.paymentservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Idempotent consumer: Razorpay delivers webhooks at-least-once (retries on timeouts / non-2xx).
 * The event id is the primary key, so a redelivered event is recognised and skipped.
 */
@Entity
@Table(name = "processed_webhook_events")
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class ProcessedWebhookEvent {
    @Id
    @Column(length = 64)
    private String eventId;

    @Column(nullable = false, length = 40)
    private String eventType;

    @Column(nullable = false)
    private Instant receivedAt;
}
