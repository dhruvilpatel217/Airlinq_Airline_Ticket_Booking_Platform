package com.airlinq.paymentservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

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
