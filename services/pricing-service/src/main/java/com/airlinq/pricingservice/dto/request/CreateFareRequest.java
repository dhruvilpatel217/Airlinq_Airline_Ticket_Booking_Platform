package com.airlinq.pricingservice.dto.request;

import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/** The airline is never taken from the body: it is derived from the caller token. */
@Data
public class CreateFareRequest {
    @NotNull
    private Long flightInstanceId;
    @NotNull
    private CabinClass cabinClass;
    @NotNull
    private FareType fareType;
    @NotNull
    @DecimalMin(value = "1.00")
    @Digits(integer = 10, fraction = 2)
    private BigDecimal baseFare;
    private boolean refundable;
    private boolean changeable;
    private Instant saleStart;
    private Instant saleEnd;
}
