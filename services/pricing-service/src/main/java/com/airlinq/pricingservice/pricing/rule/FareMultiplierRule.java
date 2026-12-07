package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.Multiplier;
import com.airlinq.pricingservice.pricing.PricingContext;

import java.util.Optional;

/**
 * Strategy for one dynamic-pricing signal (time to departure, demand, ...).
 * Returns empty when the rule has nothing to say, so neutral rules add no noise to the receipt.
 * Adding a new signal = adding one new @Component; the engine never changes (open/closed).
 */
public interface FareMultiplierRule {
    Optional<Multiplier> evaluate(PricingContext context);
}
