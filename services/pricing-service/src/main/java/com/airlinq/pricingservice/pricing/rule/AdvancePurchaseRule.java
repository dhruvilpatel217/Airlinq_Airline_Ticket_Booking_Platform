package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.Multiplier;
import com.airlinq.pricingservice.pricing.PricingContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

@Component
@Order(1)
public class AdvancePurchaseRule implements FareMultiplierRule {

    @Override
    public Optional<Multiplier> evaluate(PricingContext context) {
        long days = Duration.between(context.getPricedAt(), context.getDepartureUtc()).toDays();
        if (days >= 60) return Optional.of(of("0.90", "Early booking (60+ days before departure)"));
        if (days >= 30) return Optional.empty();
        if (days >= 14) return Optional.of(of("1.10", "Booking 14-29 days before departure"));
        if (days >= 7) return Optional.of(of("1.25", "Booking 7-13 days before departure"));
        return Optional.of(of("1.50", "Last-minute booking (under 7 days)"));
    }

    private static Multiplier of(String factor, String description) {
        return new Multiplier("ADVANCE_PURCHASE", description, new BigDecimal(factor));
    }
}
