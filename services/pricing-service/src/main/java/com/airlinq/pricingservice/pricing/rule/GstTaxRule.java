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

/** GST on the adjusted fare: one rate for economy, a higher one for premium cabins. */
@Component
@Order(1)
public class GstTaxRule implements ChargeRule {
    private final PricingProperties properties;

    public GstTaxRule(PricingProperties properties) {
        this.properties = properties;
    }

    @Override
    public Optional<PriceLine> charge(PricingContext context, BigDecimal adjustedFare) {
        BigDecimal rate = context.cabinClass().isPremium() ? properties.premiumTaxRate() : properties.economyTaxRate();
        return Optional.of(new PriceLine(PriceLineType.TAX, "GST", "GST " + Money.percent(rate),
                Money.round(adjustedFare.multiply(rate))));
    }
}
