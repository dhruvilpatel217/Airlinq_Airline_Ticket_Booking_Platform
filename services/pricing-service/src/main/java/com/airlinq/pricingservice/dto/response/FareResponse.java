package com.airlinq.pricingservice.dto.response;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareStatus;
import com.airlinq.pricingservice.enums.FareType;
import com.airlinq.pricingservice.pricing.PriceBreakdown;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;

@Data
@Builder
public class FareResponse {
    private Long id;
    private Long airlineId;
    private Long flightInstanceId;
    private String flightNumber;
    private Instant departureUtc;
    private CabinClass cabinClass;
    private FareType fareType;
    private BigDecimal baseFare;
    private String currency;
    private boolean refundable;
    private boolean changeable;
    private Instant saleStart;
    private Instant saleEnd;
    private FareStatus status;
    private boolean bookable;
    private Long version;
    private PriceBreakdown currentPrice;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
