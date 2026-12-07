package com.airlinq.pricingservice.pricing;

import java.math.BigDecimal;
import java.util.List;

/**
 * Per-passenger result of the pricing engine.
 *
 * Invariant: {@code total} is the exact sum of {@code lines}. Every line is rounded first and
 * the total is the sum of the rounded lines, so the receipt always adds up to the cent.
 *
 * @param appliedMultiplier the multiplier actually used, after the floor/ceiling clamp
 * @param appliedRules      every rule that proposed a multiplier (before clamping)
 */
public record PriceBreakdown(
        BigDecimal baseFare,
        BigDecimal appliedMultiplier,
        boolean capped,
        BigDecimal adjustedFare,
        BigDecimal taxes,
        BigDecimal fees,
        BigDecimal total,
        List<PriceLine> lines,
        List<Multiplier> appliedRules
) {
}
