package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.PriceLineType;

import java.math.BigDecimal;

/** One line of a per-passenger price breakdown. Amounts are already rounded to 2 decimals. */
public record PriceLine(PriceLineType type, String code, String description, BigDecimal amount) {
}
