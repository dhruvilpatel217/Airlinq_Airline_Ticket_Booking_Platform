package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.Multiplier;
import com.airlinq.pricingservice.pricing.PricingContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;

@Component
@Order(2)
public class LoadFactorRule implements FareMultiplierRule {

    @Override
    public Optional<Multiplier> evaluate(PricingContext context) {
        if (context.getLoadFactor().isEmpty()) return Optional.empty();
        double load = context.getLoadFactor().getAsDouble();
        if (load < 0.50) return Optional.empty();
        if (load < 0.75) return Optional.of(of("1.10", "Cabin over 50% full"));
        if (load < 0.90) return Optional.of(of("1.25", "Cabin over 75% full"));
        return Optional.of(of("1.50", "Cabin over 90% full"));
    }

    private static Multiplier of(String factor, String description) {
        return new Multiplier("LOAD_FACTOR", description, new BigDecimal(factor));
    }
}
