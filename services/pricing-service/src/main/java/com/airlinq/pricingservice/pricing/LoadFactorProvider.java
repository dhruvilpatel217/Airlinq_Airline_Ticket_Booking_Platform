package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.enums.CabinClass;

import java.util.OptionalDouble;

/**
 * Source of "how full is this cabin" (sold seats / total seats).
 *
 * Seat inventory belongs to seat-service, which does not exist yet. The pricing engine depends
 * only on this interface (dependency inversion), so plugging in a Feign-backed implementation
 * later requires no change to the engine or to any rule.
 */
public interface LoadFactorProvider {
    OptionalDouble loadFactor(Long flightInstanceId, CabinClass cabinClass);
}
