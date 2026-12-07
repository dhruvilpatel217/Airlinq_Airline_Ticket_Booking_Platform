package com.airlinq.seatservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The physical seat layout of one aircraft. Immutable once flight instances use it:
 * changing a layout under sold seats would orphan bookings. To change it, delete (only
 * allowed while unused) and recreate.
 */
@Entity
@Table(name = "seat_maps",
        uniqueConstraints = @UniqueConstraint(name = "uk_seat_map_aircraft", columnNames = "aircraft_id"),
        indexes = @Index(name = "idx_seat_map_airline", columnList = "airline_id"))
@Getter
@Setter
@NoArgsConstructor
public class SeatMap {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "airline_id", nullable = false)
    private Long airlineId;

    @Column(name = "aircraft_id", nullable = false)
    private Long aircraftId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false)
    private Integer totalSeats;

    @OneToMany(mappedBy = "seatMap", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("rowNumber ASC, columnLetter ASC")
    private List<Seat> seats = new ArrayList<>();

    @Column(nullable = false)
    private LocalDateTime createdAt;

    public void addSeat(Seat seat) {
        seat.setSeatMap(this);
        seats.add(seat);
    }

    @PrePersist
    void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
