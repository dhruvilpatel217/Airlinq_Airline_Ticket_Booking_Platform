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
        return price.lines().stream().map(PriceLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void earlyEconomyBookingGetsDiscountThenGstAndFee() {
        PriceBreakdown price = engine.price(context("5000.00", CabinClass.ECONOMY, daysFromNow(90), OptionalDouble.empty()));

        assertEquals(new BigDecimal("0.9000"), price.appliedMultiplier());
        assertEquals(new BigDecimal("4500.00"), price.adjustedFare());
        assertEquals(new BigDecimal("225.00"), price.taxes());       // 5% GST on the adjusted fare
        assertEquals(new BigDecimal("150.00"), price.fees());
        assertEquals(new BigDecimal("4875.00"), price.total());
        assertEquals(price.total(), sumOfLines(price));
        assertFalse(price.capped());
    }

    @Test
    void lastMinuteFullCabinIsCappedAtMaxMultiplier() {
        // 1.50 (under 7 days) x 1.50 (90% full) = 2.25, clamped to the 2.00 ceiling.
        PriceBreakdown price = engine.price(context("10000.00", CabinClass.BUSINESS, daysFromNow(3), OptionalDouble.of(0.95)));

        assertTrue(price.capped());
        assertEquals(new BigDecimal("2.0000"), price.appliedMultiplier());
        assertEquals(new BigDecimal("20000.00"), price.adjustedFare());
        assertEquals(new BigDecimal("2400.00"), price.taxes());      // 12% GST for premium cabins
        assertEquals(new BigDecimal("22550.00"), price.total());
        assertEquals(2, price.appliedRules().size());
    }

    @Test
    void neutralWindowAddsNoAdjustmentLine() {
        PriceBreakdown price = engine.price(context("4000.00", CabinClass.ECONOMY, daysFromNow(45), OptionalDouble.of(0.30)));

        assertEquals(new BigDecimal("1.0000"), price.appliedMultiplier());
        assertTrue(price.appliedRules().isEmpty());
        assertTrue(price.lines().stream().noneMatch(line -> line.type() == PriceLineType.DYNAMIC_ADJUSTMENT));
        assertEquals(3, price.lines().size()); // base fare, GST, convenience fee
    }

    @Test
    void everyLineIsRoundedAndLinesAlwaysAddUpToTotal() {
        // 999.99 x 1.10 = 1099.989 -> 1099.99 ; GST 5% of 1099.99 = 54.9995 -> 55.00
        PriceBreakdown price = engine.price(context("999.99", CabinClass.ECONOMY, daysFromNow(20), OptionalDouble.empty()));

        assertEquals(new BigDecimal("1099.99"), price.adjustedFare());
        assertEquals(new BigDecimal("55.00"), price.taxes());
        assertEquals(new BigDecimal("1304.99"), price.total());
        assertEquals(price.total(), sumOfLines(price));
        price.lines().forEach(line -> assertEquals(2, line.amount().scale()));
    }

    @Test
    void advancePurchaseTierBoundaries() {
        AdvancePurchaseRule rule = new AdvancePurchaseRule();
        Instant exactly60Days = daysFromNow(60);
        Instant justUnder60Days = daysFromNow(60).minus(Duration.ofMinutes(1));

        assertEquals(new BigDecimal("0.90"),
                rule.evaluate(context("100.00", CabinClass.ECONOMY, exactly60Days, OptionalDouble.empty())).orElseThrow().factor());
        assertTrue(rule.evaluate(context("100.00", CabinClass.ECONOMY, justUnder60Days, OptionalDouble.empty())).isEmpty());
    }
}
