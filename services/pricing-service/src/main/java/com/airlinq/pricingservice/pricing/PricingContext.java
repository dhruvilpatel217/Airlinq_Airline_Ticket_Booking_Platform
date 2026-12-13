package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.OptionalDouble;

@Getter
@AllArgsConstructor
public class PricingContext {
    private final Long flightInstanceId;
    private final CabinClass cabinClass;
    private final FareType fareType;
    private final BigDecimal baseFare;
    private final Instant departureUtc;
    private final Instant pricedAt;
    private final OptionalDouble loadFactor;
}
