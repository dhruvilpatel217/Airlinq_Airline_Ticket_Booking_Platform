package com.airlinq.pricingservice.pricing;

import com.airlinq.pricingservice.config.PricingProperties;
import com.airlinq.pricingservice.enums.PriceLineType;
import com.airlinq.pricingservice.pricing.rule.ChargeRule;
import com.airlinq.pricingservice.pricing.rule.FareMultiplierRule;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Turns a base fare into a final per-passenger price.
 *
 * Pipeline:
 *   1. every FareMultiplierRule proposes a multiplier (Strategy pattern)
 *   2. multipliers are multiplied together, then clamped to [min, max] (guard rail)
 *   3. adjusted fare = base fare x clamped multiplier, rounded
 *   4. every ChargeRule adds a tax/fee line computed on the adjusted fare
 *   5. total = sum of the rounded lines
 *
 * Stateless and thread-safe: rules are injected once, all inputs arrive in PricingContext.
 */
@Component
public class PricingEngine {
    private final List<FareMultiplierRule> multiplierRules;
    private final List<ChargeRule> chargeRules;
    private final PricingProperties properties;

    public PricingEngine(List<FareMultiplierRule> multiplierRules, List<ChargeRule> chargeRules,
                         PricingProperties properties) {
        this.multiplierRules = List.copyOf(multiplierRules);
        this.chargeRules = List.copyOf(chargeRules);
        this.properties = properties;
    }

    public PriceBreakdown price(PricingContext context) {
        List<Multiplier> applied = multiplierRules.stream()
                .map(rule -> rule.evaluate(context))
                .flatMap(Optional::stream)
                .toList();

        BigDecimal raw = applied.stream().map(Multiplier::factor).reduce(BigDecimal.ONE, BigDecimal::multiply);
        BigDecimal clamped = raw.max(properties.minMultiplier()).min(properties.maxMultiplier());
        boolean capped = clamped.compareTo(raw) != 0;
        BigDecimal multiplier = clamped.setScale(4, RoundingMode.HALF_UP);

        BigDecimal base = Money.round(context.baseFare());
        BigDecimal adjusted = Money.round(base.multiply(multiplier));

        List<PriceLine> lines = new ArrayList<>();
        lines.add(new PriceLine(PriceLineType.BASE_FARE, "BASE_FARE", "Base fare", base));
        if (adjusted.compareTo(base) != 0) {
            lines.add(new PriceLine(PriceLineType.DYNAMIC_ADJUSTMENT, "DYNAMIC_PRICING",
                    adjustmentDescription(applied, multiplier, capped), adjusted.subtract(base)));
        }
        for (ChargeRule rule : chargeRules) {
            rule.charge(context, adjusted).ifPresent(lines::add);
        }

        BigDecimal taxes = sum(lines, PriceLineType.TAX);
        BigDecimal fees = sum(lines, PriceLineType.FEE);
        BigDecimal total = lines.stream().map(PriceLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);

        return new PriceBreakdown(base, multiplier, capped, adjusted, taxes, fees, total,
                List.copyOf(lines), applied);
    }

    private static BigDecimal sum(List<PriceLine> lines, PriceLineType type) {
        return lines.stream().filter(line -> line.type() == type).map(PriceLine::amount)
                .reduce(BigDecimal.ZERO.setScale(Money.SCALE), BigDecimal::add);
    }

    private static String adjustmentDescription(List<Multiplier> applied, BigDecimal multiplier, boolean capped) {
        String rules = applied.stream()
                .map(m -> m.code() + " x" + m.factor().toPlainString())
                .collect(Collectors.joining(", "));
        return "Dynamic pricing x" + multiplier.stripTrailingZeros().toPlainString()
                + " (" + rules + (capped ? ", capped" : "") + ")";
    }
}
