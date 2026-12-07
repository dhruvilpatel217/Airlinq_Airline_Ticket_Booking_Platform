package com.airlinq.pricingservice.entity;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * An immutable price snapshot. Booking-service charges exactly this amount, so a fare edit or
 * a dynamic-pricing change after the customer saw the price can never change what they pay.
 */
@Entity
@Table(name = "price_quotes",
        uniqueConstraints = @UniqueConstraint(name = "uk_quote_ref", columnNames = "quote_ref"),
        indexes = @Index(name = "idx_quote_user", columnList = "user_id"))
@Getter
@Setter
@NoArgsConstructor
public class PriceQuote {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Public, unguessable identifier (UUID); the numeric id is never exposed. */
    @Column(name = "quote_ref", nullable = false, length = 36, updatable = false)
    private String quoteRef;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false)
    private Long fareId;

    /** Which version of the fare was priced: answers "why did I pay X?" in a dispute. */
    @Column(nullable = false, updatable = false)
    private Long fareVersion;

    @Column(nullable = false, updatable = false)
    private Long flightInstanceId;

    @Column(nullable = false, length = 10, updatable = false)
    private String flightNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private CabinClass cabinClass;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private FareType fareType;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(nullable = false, updatable = false)
    private Integer passengerCount;

    @Column(nullable = false, precision = 6, scale = 4, updatable = false)
    private BigDecimal appliedMultiplier;

    @Column(nullable = false, precision = 12, scale = 2, updatable = false)
    private BigDecimal perPassengerTotal;

    @Column(nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal totalAmount;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "price_quote_lines", joinColumns = @JoinColumn(name = "quote_id"))
    @OrderColumn(name = "line_no")
    private List<QuoteLine> lines = new ArrayList<>();

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false, updatable = false)
    private Instant expiresAt;

    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
