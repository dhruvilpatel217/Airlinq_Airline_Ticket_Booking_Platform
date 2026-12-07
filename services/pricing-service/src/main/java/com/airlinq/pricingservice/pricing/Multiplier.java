package com.airlinq.pricingservice.pricing;

import java.math.BigDecimal;

/** A multiplicative adjustment proposed by one rule, e.g. ADVANCE_PURCHASE x1.25. */
public record Multiplier(String code, String description, BigDecimal factor) {
}
