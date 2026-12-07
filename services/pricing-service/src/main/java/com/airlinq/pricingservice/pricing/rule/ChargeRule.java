package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.PriceLine;
import com.airlinq.pricingservice.pricing.PricingContext;

import java.math.BigDecimal;
import java.util.Optional;

/** Additive charge (tax or fee) applied on top of the dynamically adjusted fare. */
public interface ChargeRule {
    Optional<PriceLine> charge(PricingContext context, BigDecimal adjustedFare);
}
