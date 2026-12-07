package com.airlinq.pricingservice.entity;

import com.airlinq.pricingservice.enums.PriceLineType;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** One per-passenger line of a frozen quote (base fare, adjustment, tax, fee). */
@Embeddable
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class QuoteLine {
    @Enumerated(EnumType.STRING)
    @Column(name = "line_type", nullable = false, length = 30)
    private PriceLineType type;

    @Column(nullable = false, length = 40)
    private String code;

    @Column(nullable = false, length = 200)
    private String description;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;
}
