package com.airlinq.pricingservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;
import java.time.Duration;

/**
 * Tunable pricing knobs, bound from the {@code pricing.*} block in application.yml.
 * Amounts are in INR: the platform is single-currency by design (see README §4).
 */
@ConfigurationProperties(prefix = "pricing")
public record PricingProperties(
        @DefaultValue("0.80") BigDecimal minMultiplier,
        @DefaultValue("2.00") BigDecimal maxMultiplier,
        @DefaultValue("0.05") BigDecimal economyTaxRate,
        @DefaultValue("0.12") BigDecimal premiumTaxRate,
        @DefaultValue("150.00") BigDecimal convenienceFee,
        @DefaultValue("15m") Duration quoteTtl,
        @DefaultValue("9") int maxPassengersPerQuote
) {
}
