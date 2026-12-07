package com.airlinq.paymentservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** Exactly what Razorpay checkout returns to the browser's success handler. */
@Data
public class VerifyPaymentRequest {
    @NotBlank
    @Size(max = 64)
    private String razorpayOrderId;
    @NotBlank
    @Size(max = 64)
    private String razorpayPaymentId;
    @NotBlank
    @Size(max = 128)
    private String razorpaySignature;
}
