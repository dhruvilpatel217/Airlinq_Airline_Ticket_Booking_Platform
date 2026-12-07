package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.pricing.Multiplier;
import com.airlinq.pricingservice.pricing.PricingContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

/**
 * Time-to-departure pricing: early bookers get a discount, last-minute bookers pay more.
 *
 * | Days to departure | Multiplier |
 * |-------------------|------------|
 * | 60+               | 0.90       |
 * | 30 - 59           | 1.00 (neutral, no line) |
 * | 14 - 29           | 1.10       |
 * | 7 - 13            | 1.25       |
 * | under 7           | 1.50       |
 */
@Component
@Order(1)
public class AdvancePurchaseRule implements FareMultiplierRule {

    @Override
    public Optional<Multiplier> evaluate(PricingContext context) {
        long days = Duration.between(context.pricedAt(), context.departureUtc()).toDays();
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
