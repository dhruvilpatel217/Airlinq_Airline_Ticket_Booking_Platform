package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.CabinClass;

import java.util.OptionalDouble;

public interface LoadFactorProvider {
    OptionalDouble loadFactor(Long flightInstanceId, CabinClass cabinClass);
}
