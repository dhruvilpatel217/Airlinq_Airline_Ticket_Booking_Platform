package com.airlinq.pricingservice.pricing;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.math.BigDecimal;
import java.util.List;

@Getter
@AllArgsConstructor
public class PriceBreakdown {
    private final BigDecimal baseFare;
    private final BigDecimal appliedMultiplier;
    private final boolean capped;
    private final BigDecimal adjustedFare;
    private final BigDecimal taxes;
    private final BigDecimal fees;
    private final BigDecimal total;
    private final List<PriceLine> lines;
    private final List<Multiplier> appliedRules;
}
