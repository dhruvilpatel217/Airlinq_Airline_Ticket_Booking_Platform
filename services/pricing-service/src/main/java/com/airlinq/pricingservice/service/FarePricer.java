package com.airlinq.pricingservice.service;

import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.pricing.LoadFactorProvider;
import com.airlinq.pricingservice.pricing.PriceBreakdown;
import com.airlinq.pricingservice.pricing.PricingContext;
import com.airlinq.pricingservice.pricing.PricingEngine;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** Adapts a Fare entity to the entity-agnostic PricingEngine. */
@Component
public class FarePricer {
    private final PricingEngine engine;
    private final LoadFactorProvider loadFactorProvider;

    public FarePricer(PricingEngine engine, LoadFactorProvider loadFactorProvider) {
        this.engine = engine;
        this.loadFactorProvider = loadFactorProvider;
    }

    /**
     * @param departureUtc pass the stored value for display prices, or the live value from
     *                     flight-ops-service when the price will be binding (quotes)
     */
    public PriceBreakdown price(Fare fare, Instant departureUtc, Instant now) {
        return engine.price(new PricingContext(
                fare.getFlightInstanceId(),
                fare.getCabinClass(),
                fare.getFareType(),
                fare.getBaseFare(),
                departureUtc,
                now,
                loadFactorProvider.loadFactor(fare.getFlightInstanceId(), fare.getCabinClass())));
    }
}
