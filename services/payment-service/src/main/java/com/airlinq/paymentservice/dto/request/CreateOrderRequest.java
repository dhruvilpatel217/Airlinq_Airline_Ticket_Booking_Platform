package com.airlinq.paymentservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateOrderRequest {
    @NotBlank
    @Size(max = 12)
    private String bookingRef;
}
