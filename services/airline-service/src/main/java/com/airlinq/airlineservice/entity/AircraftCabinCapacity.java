package com.airlinq.airlineservice.entity;

import com.airlinq.airlineservice.enums.CabinClass;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(
        name = "aircraft_cabin_capacities",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_aircraft_cabin_capacity", columnNames = {"aircraft_id", "cabin_class"})
        },
        indexes = {
                @Index(name = "idx_aircraft_cabin_capacity_aircraft", columnList = "aircraft_id"),
                @Index(name = "idx_aircraft_cabin_capacity_class", columnList = "cabin_class")
        }
)
public class AircraftCabinCapacity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "aircraft_id", nullable = false)
    private Aircraft aircraft;

    @Enumerated(EnumType.STRING)
    @Column(name = "cabin_class", nullable = false, length = 30)
    private CabinClass cabinClass;

    @Column(name = "seat_count", nullable = false)
    private Integer seatCount;
}
