package com.airlinq.bookingservice.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class ConfirmBookingRequest {
    @NotBlank
    @Size(max = 64)
    private String paymentId;

    @NotNull
    @DecimalMin("0.01")
    private BigDecimal amount;
}
