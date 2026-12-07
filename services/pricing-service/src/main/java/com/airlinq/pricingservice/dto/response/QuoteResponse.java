package com.airlinq.pricingservice.dto.response;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import com.airlinq.pricingservice.pricing.PriceLine;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Data
@Builder
public class QuoteResponse {
    private String quoteId;
    private Long fareId;
    private Long fareVersion;
    private Long flightInstanceId;
    private String flightNumber;
    private CabinClass cabinClass;
    private FareType fareType;
    private String currency;
    private Integer passengerCount;
    private BigDecimal appliedMultiplier;
    /** Per-passenger lines; they add up exactly to perPassengerTotal. */
    private List<PriceLine> lines;
    private BigDecimal perPassengerTotal;
    private BigDecimal totalAmount;
    private Instant createdAt;
    private Instant expiresAt;
    private boolean expired;
}
