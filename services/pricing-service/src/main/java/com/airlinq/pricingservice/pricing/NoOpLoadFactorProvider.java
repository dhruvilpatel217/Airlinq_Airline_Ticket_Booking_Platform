package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.CabinClass;
import org.springframework.stereotype.Component;

import java.util.OptionalDouble;

/**
 * Placeholder until seat-service exists: reports "unknown", so LoadFactorRule stays neutral.
 * Replace with a seat-service backed implementation once seat inventory is built.
 */
@Component
public class NoOpLoadFactorProvider implements LoadFactorProvider {
    @Override
    public OptionalDouble loadFactor(Long flightInstanceId, CabinClass cabinClass) {
        return OptionalDouble.empty();
    }
}
