package com.airlinq.pricingservice.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class CreateQuoteRequest {
    @NotNull
    private Long fareId;
    /** Upper bound comes from pricing.max-passengers-per-quote and is checked in the service. */
    @NotNull
    @Min(1)
    private Integer passengerCount;
}
