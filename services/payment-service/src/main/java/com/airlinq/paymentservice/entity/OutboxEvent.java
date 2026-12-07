package com.airlinq.paymentservice.entity;

import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.OutboxStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Transactional outbox row: written in the SAME transaction as the payment state change that
 * requires it, then delivered asynchronously by OutboxRelay with retries.
 *
 * Why: "update payment, then call booking-service" can crash between the two (money captured,
 * booking never told). "Call booking-service, then update payment" can do the call and then fail
 * to record it. Writing the intent atomically with the state change removes both gaps.
 */
@Entity
@Table(name = "payment_outbox",
        uniqueConstraints = @UniqueConstraint(name = "uk_outbox_payment_type", columnNames = {"payment_id", "event_type"}),
        indexes = @Index(name = "idx_outbox_due", columnList = "status, next_attempt_at"))
@Getter
@Setter
@NoArgsConstructor
public class OutboxEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private Long paymentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 30, updatable = false)
    private OutboxEventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private OutboxStatus status = OutboxStatus.PENDING;

    @Column(nullable = false)
    private Integer attempts = 0;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    /** Lease: while in the future, other relay instances skip this row. */
    private Instant lockedUntil;

    @Column(length = 64)
    private String lockedBy;

    @Column(length = 500)
    private String lastError;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;
}
