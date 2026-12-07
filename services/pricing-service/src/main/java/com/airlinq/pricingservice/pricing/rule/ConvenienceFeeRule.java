package com.airlinq.pricingservice.pricing.rule;

import com.airlinq.pricingservice.config.PricingProperties;
import com.airlinq.pricingservice.enums.PriceLineType;
import com.airlinq.pricingservice.pricing.Money;
import com.airlinq.pricingservice.pricing.PriceLine;
import com.airlinq.pricingservice.pricing.PricingContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;

/** Flat per-passenger platform fee. */
@Component
@Order(2)
public class ConvenienceFeeRule implements ChargeRule {
    private final PricingProperties properties;

    public ConvenienceFeeRule(PricingProperties properties) {
        this.properties = properties;
    }

    @Override
    public Optional<PriceLine> charge(PricingContext context, BigDecimal adjustedFare) {
        if (properties.convenienceFee().signum() == 0) return Optional.empty();
        return Optional.of(new PriceLine(PriceLineType.FEE, "CONVENIENCE_FEE", "Convenience fee",
                Money.round(properties.convenienceFee())));
    }
}
