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

    @Column(name = "booking_ref", nullable = false, length = 12, updatable = false)
    private String bookingRef;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "idempotency_key", nullable = false, length = 64, updatable = false)
    private String idempotencyKey;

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

    @Column(nullable = false)
    private boolean refundRequired;

    @Column(length = 64)
    private String paymentId;

    private Instant refundRequestedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "seat_sync_action", nullable = false, length = 10)
    private SeatSyncAction seatSyncAction = SeatSyncAction.NONE;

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
