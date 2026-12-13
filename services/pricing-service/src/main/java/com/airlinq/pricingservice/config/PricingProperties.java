package com.airlinq.pricingservice.config;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;

@ConfigurationProperties(prefix = "pricing")
@Getter
@Setter
@NoArgsConstructor
public class PricingProperties {
    private BigDecimal minMultiplier = new BigDecimal("0.80");
    private BigDecimal maxMultiplier = new BigDecimal("2.00");
    private BigDecimal economyTaxRate = new BigDecimal("0.05");
    private BigDecimal premiumTaxRate = new BigDecimal("0.12");
    private BigDecimal convenienceFee = new BigDecimal("150.00");
    private Duration quoteTtl = Duration.ofMinutes(15);
    private int maxPassengersPerQuote = 9;
}
