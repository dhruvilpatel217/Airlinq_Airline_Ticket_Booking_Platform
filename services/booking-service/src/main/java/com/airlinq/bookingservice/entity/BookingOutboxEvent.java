package com.airlinq.bookingservice.entity;

import com.airlinq.bookingservice.enums.BookingEventType;
import com.airlinq.bookingservice.enums.OutboxStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

@Entity
@Table(name = "booking_outbox",
        uniqueConstraints = @UniqueConstraint(name = "uk_booking_outbox_event_id", columnNames = "event_id"),
        indexes = @Index(name = "idx_booking_outbox_due", columnList = "status, next_attempt_at"))
@Getter
@Setter
@NoArgsConstructor
public class BookingOutboxEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, length = 80, updatable = false)
    private String eventId;

    @Column(name = "booking_id", nullable = false, updatable = false)
    private Long bookingId;

    @Column(name = "booking_ref", nullable = false, length = 12, updatable = false)
    private String bookingRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "event_type", nullable = false, length = 30, updatable = false)
    private BookingEventType eventType;

    @Column(nullable = false, columnDefinition = "TEXT", updatable = false)
    private String payload;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 10)
    private OutboxStatus status = OutboxStatus.PENDING;

    @Column(nullable = false)
    private Integer attempts = 0;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    private Instant lockedUntil;

    @Column(length = 64)
    private String lockedBy;

    @Column(length = 500)
    private String lastError;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;
}
