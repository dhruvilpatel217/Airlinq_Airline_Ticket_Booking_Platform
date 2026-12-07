package com.airlinq.seatservice.entity;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A physical seat on an aircraft (e.g. 12A). Template for one SeatInstance per flight. */
@Entity
@Table(name = "seats",
        uniqueConstraints = @UniqueConstraint(name = "uk_seat_map_number", columnNames = {"seat_map_id", "seat_number"}))
@Getter
@Setter
@NoArgsConstructor
public class Seat {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "seat_map_id", nullable = false)
    private SeatMap seatMap;

    @Column(name = "seat_number", nullable = false, length = 5)
    private String seatNumber;

    /** Column is "seat_row": ROW_NUMBER is a reserved word (window function) in MySQL 8. */
    @Column(name = "seat_row", nullable = false)
    private Integer rowNumber;

    @Column(nullable = false, length = 1)
    private String columnLetter;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CabinClass cabinClass;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private SeatType seatType;

    @Column(nullable = false)
    private boolean extraLegroom;
}
