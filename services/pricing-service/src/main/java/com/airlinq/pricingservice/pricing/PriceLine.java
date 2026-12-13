package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.PriceLineType;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.math.BigDecimal;

@Getter
@AllArgsConstructor
public class PriceLine {
    private final PriceLineType type;
    private final String code;
    private final String description;
    private final BigDecimal amount;
}
