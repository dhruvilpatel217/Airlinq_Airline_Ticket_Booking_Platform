package com.airlinq.pricingservice.pricing;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.math.BigDecimal;

@Getter
@AllArgsConstructor
public class Multiplier {
    private final String code;
    private final String description;
    private final BigDecimal factor;
}
