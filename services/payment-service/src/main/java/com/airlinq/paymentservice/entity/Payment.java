package com.airlinq.paymentservice.entity;

import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.PaymentStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "payments",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_payment_ref", columnNames = "payment_ref"),
                @UniqueConstraint(name = "uk_payment_gateway_order", columnNames = "gateway_order_id"),
                @UniqueConstraint(name = "uk_payment_gateway_payment", columnNames = "gateway_payment_id"),
                @UniqueConstraint(name = "uk_payment_open_order", columnNames = "open_order_key")
        },
        indexes = {
                @Index(name = "idx_payment_booking", columnList = "booking_ref"),
                @Index(name = "idx_payment_user_created", columnList = "user_id, created_at")
        })
@Getter
@Setter
@NoArgsConstructor
public class Payment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Our public id (PAY...). Sent to booking-service as the paymentId. */
    @Column(name = "payment_ref", nullable = false, length = 20, updatable = false)
    private String paymentRef;

    @Column(name = "booking_ref", nullable = false, length = 12, updatable = false)
    private String bookingRef;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal amount;

    /** Smallest currency unit (paise): what the gateway API expects. Never floating point. */
    @Column(nullable = false, updatable = false)
    private Long amountMinor;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(nullable = false, length = 20, updatable = false)
    private String gateway;

    @Column(name = "gateway_order_id", nullable = false, length = 64, updatable = false)
    private String gatewayOrderId;

    @Column(name = "gateway_payment_id", length = 64)
    private String gatewayPaymentId;

    /**
     * = booking_ref while this payment is CREATED, NULL otherwise. The unique key on it means
     * "at most one open order per booking" (MySQL has no partial unique indexes; NULLs don't collide).
     */
    @Column(name = "open_order_key", length = 12)
    private String openOrderKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status = PaymentStatus.CREATED;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingOutcome bookingOutcome = BookingOutcome.PENDING;

    @Column(length = 80)
    private String failureReason;

    @Column(length = 64)
    private String refundId;

    private Instant capturedAt;
    private Instant refundedAt;

    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;
}
