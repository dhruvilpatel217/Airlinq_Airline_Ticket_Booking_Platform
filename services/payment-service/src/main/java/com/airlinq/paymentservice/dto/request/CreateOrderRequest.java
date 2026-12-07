package com.airlinq.paymentservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** Only the booking reference: the amount is read from booking-service, never from the client. */
@Data
public class CreateOrderRequest {
    @NotBlank
    @Size(max = 12)
    private String bookingRef;
}
