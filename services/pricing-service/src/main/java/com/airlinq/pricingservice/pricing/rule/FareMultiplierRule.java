package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.Multiplier;
import com.airlinq.pricingservice.pricing.PricingContext;

import java.util.Optional;

public interface FareMultiplierRule {
    Optional<Multiplier> evaluate(PricingContext context);
}
