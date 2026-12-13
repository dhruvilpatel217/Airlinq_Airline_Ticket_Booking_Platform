package com.airlinq.pricingservice.dto.request;

import com.airlinq.pricingservice.enums.FareStatus;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

@Data
public class UpdateFareRequest {
    @NotNull
    private Long version;
    @NotNull
    @DecimalMin(value = "1.00")
    @Digits(integer = 10, fraction = 2)
    private BigDecimal baseFare;
    private boolean refundable;
    private boolean changeable;
    private Instant saleStart;
    private Instant saleEnd;
    @NotNull
    private FareStatus status;
}
