package com.airlinq.paymentservice.dto.response;

import com.airlinq.paymentservice.enums.PaymentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderResponse {

    private String paymentRef;
    private String bookingRef;
    private String gateway;
    private String gatewayKeyId;
    private String gatewayOrderId;
    private BigDecimal amount;
    private Long amountMinor;
    private String currency;
    private PaymentStatus status;
}
