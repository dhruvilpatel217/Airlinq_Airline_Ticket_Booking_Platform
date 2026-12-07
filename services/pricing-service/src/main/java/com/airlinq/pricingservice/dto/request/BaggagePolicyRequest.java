package com.airlinq.pricingservice.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class BaggagePolicyRequest {
    @NotNull @Min(0) @Max(3)
    private Integer cabinBagPieces;
    @NotNull @Min(1) @Max(15)
    private Integer cabinBagMaxKg;
    @NotNull @Min(0) @Max(5)
    private Integer checkedBagPieces;
    @NotNull @Min(0) @Max(50)
    private Integer checkedBagMaxKg;
    @DecimalMin(value = "0.00")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal extraBagFee;
    @Size(max = 500)
    private String notes;
}
