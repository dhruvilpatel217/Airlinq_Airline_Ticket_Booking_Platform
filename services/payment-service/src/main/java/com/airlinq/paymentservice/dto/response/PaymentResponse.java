package com.airlinq.paymentservice.dto.response;

import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.PaymentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentResponse {

    private String paymentRef;
    private String bookingRef;
    private PaymentStatus status;
    private BookingOutcome bookingOutcome;
    private BigDecimal amount;
    private String currency;
    private String gateway;
    private String gatewayOrderId;
    private String gatewayPaymentId;
    private String refundId;
    private String failureReason;
    private Instant capturedAt;
    private Instant refundedAt;
    private Instant createdAt;
}
