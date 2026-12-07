package com.airlinq.pricingservice.dto.response;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

/** "From INR X" badge on one search result. */
@Data
@Builder
public class LowestFareResponse {
    private Long flightInstanceId;
    private Long fareId;
    private CabinClass cabinClass;
    private FareType fareType;
    private BigDecimal pricePerPassenger;
    private String currency;
}
