package com.airlinq.bookingservice.entity;

import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "bookings",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_booking_ref", columnNames = "booking_ref"),
                @UniqueConstraint(name = "uk_booking_user_idempotency_key", columnNames = {"user_id", "idempotency_key"})
        },
        indexes = {
                @Index(name = "idx_booking_status_expires", columnList = "status, expires_at"),
                @Index(name = "idx_booking_user_created", columnList = "user_id, created_at"),
                @Index(name = "idx_booking_seat_sync", columnList = "seat_sync_action")
        })
@Getter
@Setter
@NoArgsConstructor
public class Booking {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** PNR-style public reference, e.g. AQ7K2M9P. Also the hold reference in seat-service. */
    @Column(name = "booking_ref", nullable = false, length = 12, updatable = false)
    private String bookingRef;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    /** Client-generated key; (user_id, idempotency_key) is unique, so a retry can't create a 2nd booking. */
    @Column(name = "idempotency_key", nullable = false, length = 64, updatable = false)
    private String idempotencyKey;

    /** SHA-256 of the request body: detects the same key reused for a different request. */
    @Column(name = "request_hash", nullable = false, length = 64, updatable = false)
    private String requestHash;

    @Column(nullable = false, updatable = false)
    private Long flightInstanceId;

    @Column(nullable = false, updatable = false)
    private Long airlineId;

    @Column(nullable = false, length = 10, updatable = false)
    private String flightNumber;

    @Column(nullable = false, updatable = false)
    private Instant departureUtc;

    @Column(nullable = false, length = 20, updatable = false)
    private String cabinClass;

    @Column(nullable = false, length = 20, updatable = false)
    private String fareType;

    @Column(nullable = false, updatable = false)
    private Long fareId;

    /** Pricing quote whose frozen amount this booking charges. */
    @Column(nullable = false, length = 36, updatable = false)
    private String quoteId;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal totalAmount;

    @Column(nullable = false, updatable = false)
    private Integer passengerCount;

    @Column(nullable = false, length = 120)
    private String contactEmail;

    @Column(nullable = false, length = 20)
    private String contactPhone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingStatus status = BookingStatus.INITIATED;

    @Column(length = 60)
    private String failureReason;

    /** Money was (or may have been) taken but the seats are not delivered: payment-service must refund. */
    @Column(nullable = false)
    private boolean refundRequired;

    @Column(length = 64)
    private String paymentId;

    /**
     * When payment-service accepted the refund request for a cancelled, paid booking. NULL while
     * refundRequired and still owed: the maintenance job keeps asking until this is set.
     */
    private Instant refundRequestedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "seat_sync_action", nullable = false, length = 10)
    private SeatSyncAction seatSyncAction = SeatSyncAction.NONE;

    /** Payment deadline while PAYMENT_PENDING. */
    @Column(name = "expires_at")
    private Instant expiresAt;

    private Instant confirmedAt;
    private Instant cancelledAt;

    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    private Instant updatedAt;

    @OneToMany(mappedBy = "booking", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<BookingPassenger> passengers = new ArrayList<>();

    public void addPassenger(BookingPassenger passenger) {
        passenger.setBooking(this);
        passengers.add(passenger);
    }

    public List<Long> seatInstanceIds() {
        return passengers.stream().map(BookingPassenger::getSeatInstanceId).toList();
    }

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
