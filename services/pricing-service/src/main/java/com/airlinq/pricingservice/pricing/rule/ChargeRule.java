package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.PriceLine;
import com.airlinq.pricingservice.pricing.PricingContext;

import java.math.BigDecimal;
import java.util.Optional;

public interface ChargeRule {
    Optional<PriceLine> charge(PricingContext context, BigDecimal adjustedFare);
}
