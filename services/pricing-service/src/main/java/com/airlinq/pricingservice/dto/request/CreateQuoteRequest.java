package com.airlinq.pricingservice.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class CreateQuoteRequest {
    @NotNull
    private Long fareId;
    @NotNull
    @Min(1)
    private Integer passengerCount;
}
