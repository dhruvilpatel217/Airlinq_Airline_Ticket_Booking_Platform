package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.CabinClass;
import org.springframework.stereotype.Component;

import java.util.OptionalDouble;

@Component
public class NoOpLoadFactorProvider implements LoadFactorProvider {
    @Override
    public OptionalDouble loadFactor(Long flightInstanceId, CabinClass cabinClass) {
        return OptionalDouble.empty();
    }
}
