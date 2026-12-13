package com.airlinq.pricingservice;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import com.airlinq.pricingservice.enums.PriceLineType;
import com.airlinq.pricingservice.pricing.PriceBreakdown;
import com.airlinq.pricingservice.pricing.PriceLine;
import com.airlinq.pricingservice.pricing.PricingContext;
import com.airlinq.pricingservice.pricing.PricingEngine;
import com.airlinq.pricingservice.pricing.rule.AdvancePurchaseRule;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalDouble;

import static com.airlinq.pricingservice.TestFixtures.NOW;
import static com.airlinq.pricingservice.TestFixtures.daysFromNow;
import static org.junit.jupiter.api.Assertions.*;

class PricingEngineTest {
    private final PricingEngine engine = TestFixtures.engine();

    private static PricingContext context(String baseFare, CabinClass cabin, Instant departure, OptionalDouble load) {
        return new PricingContext(1L, cabin, FareType.STANDARD, new BigDecimal(baseFare), departure, NOW, load);
    }

    private static BigDecimal sumOfLines(PriceBreakdown price) {
        return price.getLines().stream().map(PriceLine::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void earlyEconomyBookingGetsDiscountThenGstAndFee() {
        PriceBreakdown price = engine.price(context("5000.00", CabinClass.ECONOMY, daysFromNow(90), OptionalDouble.empty()));

        assertEquals(new BigDecimal("0.9000"), price.getAppliedMultiplier());
        assertEquals(new BigDecimal("4500.00"), price.getAdjustedFare());
        assertEquals(new BigDecimal("225.00"), price.getTaxes());
        assertEquals(new BigDecimal("150.00"), price.getFees());
        assertEquals(new BigDecimal("4875.00"), price.getTotal());
        assertEquals(price.getTotal(), sumOfLines(price));
        assertFalse(price.isCapped());
    }

    @Test
    void lastMinuteFullCabinIsCappedAtMaxMultiplier() {
        PriceBreakdown price = engine.price(context("10000.00", CabinClass.BUSINESS, daysFromNow(3), OptionalDouble.of(0.95)));

        assertTrue(price.isCapped());
        assertEquals(new BigDecimal("2.0000"), price.getAppliedMultiplier());
        assertEquals(new BigDecimal("20000.00"), price.getAdjustedFare());
        assertEquals(new BigDecimal("2400.00"), price.getTaxes());
        assertEquals(new BigDecimal("22550.00"), price.getTotal());
        assertEquals(2, price.getAppliedRules().size());
    }

    @Test
    void neutralWindowAddsNoAdjustmentLine() {
        PriceBreakdown price = engine.price(context("4000.00", CabinClass.ECONOMY, daysFromNow(45), OptionalDouble.of(0.30)));

        assertEquals(new BigDecimal("1.0000"), price.getAppliedMultiplier());
        assertTrue(price.getAppliedRules().isEmpty());
        assertTrue(price.getLines().stream().noneMatch(line -> line.getType() == PriceLineType.DYNAMIC_ADJUSTMENT));
        assertEquals(3, price.getLines().size());
    }

    @Test
    void everyLineIsRoundedAndLinesAlwaysAddUpToTotal() {
        PriceBreakdown price = engine.price(context("999.99", CabinClass.ECONOMY, daysFromNow(20), OptionalDouble.empty()));

        assertEquals(new BigDecimal("1099.99"), price.getAdjustedFare());
        assertEquals(new BigDecimal("55.00"), price.getTaxes());
        assertEquals(new BigDecimal("1304.99"), price.getTotal());
        assertEquals(price.getTotal(), sumOfLines(price));
        price.getLines().forEach(line -> assertEquals(2, line.getAmount().scale()));
    }

    @Test
    void advancePurchaseTierBoundaries() {
        AdvancePurchaseRule rule = new AdvancePurchaseRule();
        Instant exactly60Days = daysFromNow(60);
        Instant justUnder60Days = daysFromNow(60).minus(Duration.ofMinutes(1));

        assertEquals(new BigDecimal("0.90"),
                rule.evaluate(context("100.00", CabinClass.ECONOMY, exactly60Days, OptionalDouble.empty())).orElseThrow().getFactor());
        assertTrue(rule.evaluate(context("100.00", CabinClass.ECONOMY, justUnder60Days, OptionalDouble.empty())).isEmpty());
    }
}
