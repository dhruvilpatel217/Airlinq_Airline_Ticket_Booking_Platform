package com.airlinq.pricingservice;

import com.airlinq.pricingservice.config.PricingProperties;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import com.airlinq.pricingservice.pricing.PricingEngine;
import com.airlinq.pricingservice.pricing.rule.AdvancePurchaseRule;
import com.airlinq.pricingservice.pricing.rule.ConvenienceFeeRule;
import com.airlinq.pricingservice.pricing.rule.GstTaxRule;
import com.airlinq.pricingservice.pricing.rule.LoadFactorRule;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

final class TestFixtures {
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    static final PricingProperties PROPERTIES = properties();

    private TestFixtures() {
    }

    private static PricingProperties properties() {
        PricingProperties properties = new PricingProperties();
        properties.setMinMultiplier(new BigDecimal("0.80"));
        properties.setMaxMultiplier(new BigDecimal("2.00"));
        properties.setEconomyTaxRate(new BigDecimal("0.05"));
        properties.setPremiumTaxRate(new BigDecimal("0.12"));
        properties.setConvenienceFee(new BigDecimal("150.00"));
        properties.setQuoteTtl(Duration.ofMinutes(15));
        properties.setMaxPassengersPerQuote(9);
        return properties;
    }

    static PricingEngine engine() {
        return new PricingEngine(
                List.of(new AdvancePurchaseRule(), new LoadFactorRule()),
                List.of(new GstTaxRule(PROPERTIES), new ConvenienceFeeRule(PROPERTIES)),
                PROPERTIES);
    }

    static Instant daysFromNow(long days) {
        return NOW.plus(Duration.ofDays(days));
    }

    static Fare fare(long id, long airlineId, String baseFare, CabinClass cabin, Instant departure, long version) {
        Fare fare = new Fare();
        fare.setId(id);
        fare.setAirlineId(airlineId);
        fare.setFlightInstanceId(500L);
        fare.setFlightNumber("AQ101");
        fare.setDepartureUtc(departure);
        fare.setCabinClass(cabin);
        fare.setFareType(FareType.STANDARD);
        fare.setBaseFare(new BigDecimal(baseFare));
        fare.setVersion(version);
        return fare;
    }
}
