package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.OptionalDouble;

/**
 * Everything a pricing rule may look at. Rules are pure functions of this object, which
 * keeps them trivially unit-testable (no Spring, no database, no clock).
 *
 * @param pricedAt   "now", passed in rather than read from the clock so tests are deterministic
 * @param loadFactor fraction of seats already sold in this cabin (0.0 - 1.0), if known
 */
public record PricingContext(
        Long flightInstanceId,
        CabinClass cabinClass,
        FareType fareType,
        BigDecimal baseFare,
        Instant departureUtc,
        Instant pricedAt,
        OptionalDouble loadFactor
) {
}
