package com.airlinq.pricingservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Baggage allowance sold with one fare (1:1). Different fare types get different allowances. */
@Entity
@Table(name = "baggage_policies",
        uniqueConstraints = @UniqueConstraint(name = "uk_baggage_fare", columnNames = "fare_id"))
@Getter
@Setter
@NoArgsConstructor
public class BaggagePolicy {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "fare_id", nullable = false)
    private Fare fare;

    @Column(nullable = false)
    private Integer cabinBagPieces;

    @Column(nullable = false)
    private Integer cabinBagMaxKg;

    @Column(nullable = false)
    private Integer checkedBagPieces;

    @Column(nullable = false)
    private Integer checkedBagMaxKg;

    /** Price per extra checked bag, INR. */
    @Column(precision = 10, scale = 2)
    private BigDecimal extraBagFee;

    @Column(length = 500)
    private String notes;

    @Version
    private Long version;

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
