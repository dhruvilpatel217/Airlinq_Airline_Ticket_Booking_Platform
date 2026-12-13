package com.airlinq.pricingservice.entity;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareStatus;
import com.airlinq.pricingservice.enums.FareType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;

@Entity
@Table(name = "fares",
        uniqueConstraints = @UniqueConstraint(name = "uk_fare_instance_cabin_type",
                columnNames = {"flight_instance_id", "cabin_class", "fare_type"}),
        indexes = @Index(name = "idx_fare_instance_status", columnList = "flight_instance_id, status"))
@Getter
@Setter
@NoArgsConstructor
public class Fare {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "airline_id", nullable = false)
    private Long airlineId;

    @Column(name = "flight_instance_id", nullable = false)
    private Long flightInstanceId;

    @Column(name = "flight_number", nullable = false, length = 10)
    private String flightNumber;

    @Column(name = "departure_utc", nullable = false)
    private Instant departureUtc;

    @Enumerated(EnumType.STRING)
    @Column(name = "cabin_class", nullable = false, length = 20)
    private CabinClass cabinClass;

    @Enumerated(EnumType.STRING)
    @Column(name = "fare_type", nullable = false, length = 20)
    private FareType fareType;

    @Column(name = "base_fare", nullable = false, precision = 12, scale = 2)
    private BigDecimal baseFare;

    @Column(nullable = false, length = 3)
    private String currency = "INR";

    @Column(nullable = false)
    private boolean refundable;

    @Column(nullable = false)
    private boolean changeable;

    private Instant saleStart;
    private Instant saleEnd;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FareStatus status = FareStatus.ACTIVE;

    @Version
    private Long version;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public boolean isOnSaleAt(Instant now) {
        return status == FareStatus.ACTIVE
                && (saleStart == null || !now.isBefore(saleStart))
                && (saleEnd == null || now.isBefore(saleEnd));
    }

    public boolean isBookableAt(Instant now) {
        return isOnSaleAt(now) && departureUtc.isAfter(now);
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
