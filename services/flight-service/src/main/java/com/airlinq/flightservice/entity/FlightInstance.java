package com.airlinq.flightservice.entity;

import com.airlinq.flightservice.enums.FlightInstanceStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "flight_instances", uniqueConstraints = @UniqueConstraint(name = "uk_instance_schedule_date", columnNames = {"schedule_id", "flight_date"}))
@Getter
@Setter
@NoArgsConstructor
public class FlightInstance {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "schedule_id", nullable = false)
    private FlightSchedule schedule;

    @Column(nullable = false, length = 10)
    private String flightNumber;

    @Column(name = "flight_date", nullable = false)
    private LocalDate flightDate;

    @Column(name = "origin_airport_id", nullable = false)
    private Long originAirportId;

    @Column(name = "destination_airport_id", nullable = false)
    private Long destinationAirportId;

    @Column(name = "origin_timezone", nullable = false, length = 64)
    private String originTimezone;

    @Column(name = "destination_timezone", nullable = false, length = 64)
    private String destinationTimezone;

    @Column(name = "airline_id", nullable = false)
    private Long airlineId;

    @Column(name = "aircraft_id", nullable = false)
    private Long aircraftId;

    @Column(nullable = false)
    private Instant departureUtc;

    @Column(nullable = false)
    private Instant arrivalUtc;

    @Column(nullable = false)
    private Integer durationMinutes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FlightInstanceStatus status = FlightInstanceStatus.SCHEDULED;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = LocalDateTime.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
