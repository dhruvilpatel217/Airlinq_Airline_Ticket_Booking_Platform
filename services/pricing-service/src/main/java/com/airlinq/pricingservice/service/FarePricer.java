package com.airlinq.pricingservice.service;

import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.pricing.LoadFactorProvider;
import com.airlinq.pricingservice.pricing.PriceBreakdown;
import com.airlinq.pricingservice.pricing.PricingContext;
import com.airlinq.pricingservice.pricing.PricingEngine;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class FarePricer {
    private final PricingEngine engine;
    private final LoadFactorProvider loadFactorProvider;

    public FarePricer(PricingEngine engine, LoadFactorProvider loadFactorProvider) {
        this.engine = engine;
        this.loadFactorProvider = loadFactorProvider;
    }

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
