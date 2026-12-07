package com.airlinq.bookingservice.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/** Sent by payment-service after the payment gateway confirmed the charge. */
@Data
public class ConfirmBookingRequest {
    @NotBlank
    @Size(max = 64)
    private String paymentId;

    /** Amount actually captured; must equal the booking total or the booking is not confirmed. */
    @NotNull
    @DecimalMin("0.01")
    private BigDecimal amount;
}
