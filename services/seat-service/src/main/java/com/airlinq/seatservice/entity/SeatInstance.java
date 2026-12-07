package com.airlinq.seatservice.entity;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.enums.SeatType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * One seat on one dated flight: the unit of inventory that is held, booked and released.
 *
 * Seat details (number, cabin, type) are copied from {@link Seat} at generation time so the
 * seat-selection screen is served from this one table without joins.
 *
 * All status changes go through conditional UPDATEs in SeatInstanceRepository, never through
 * "load entity, check status, save" (which races). See SeatHoldServiceImpl.
 */
@Entity
@Table(name = "seat_instances",
        uniqueConstraints = @UniqueConstraint(name = "uk_seat_instance_flight_seat", columnNames = {"flight_instance_id", "seat_id"}),
        indexes = {
                @Index(name = "idx_seat_instance_flight_status", columnList = "flight_instance_id, status"),
                @Index(name = "idx_seat_instance_status_held_until", columnList = "status, held_until"),
                @Index(name = "idx_seat_instance_hold_ref", columnList = "hold_ref")
        })
@Getter
@Setter
@NoArgsConstructor
public class SeatInstance {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "flight_instance_id", nullable = false)
    private Long flightInstanceId;

    @Column(name = "airline_id", nullable = false)
    private Long airlineId;

    @Column(name = "seat_map_id", nullable = false)
    private Long seatMapId;

    @Column(name = "seat_id", nullable = false)
    private Long seatId;

    @Column(name = "seat_number", nullable = false, length = 5)
    private String seatNumber;

    /** Column is "seat_row": ROW_NUMBER is a reserved word (window function) in MySQL 8. */
    @Column(name = "seat_row", nullable = false)
    private Integer rowNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CabinClass cabinClass;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private SeatType seatType;

    @Column(nullable = false)
    private boolean extraLegroom;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SeatStatus status = SeatStatus.AVAILABLE;

    /** Booking reference that holds (or booked) this seat. Null when AVAILABLE/BLOCKED. */
    @Column(name = "hold_ref", length = 64)
    private String holdRef;

    @Column(name = "held_by_user_id")
    private Long heldByUserId;

    /** End of the hold. A HELD seat past this instant is treated as AVAILABLE immediately. */
    @Column(name = "held_until")
    private Instant heldUntil;

    /** Bumped by every conditional UPDATE as well (see repository). */
    @Version
    private Long version;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /** Status a customer should see: an expired hold is just an available seat. */
    public SeatStatus effectiveStatus(Instant now) {
        if (status == SeatStatus.HELD && heldUntil != null && !heldUntil.isAfter(now)) return SeatStatus.AVAILABLE;
        return status;
    }

    @PrePersist
    void onCreate() {
        createdAt = LocalDateTime.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
