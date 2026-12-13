package com.airlinq.paymentservice.service;

import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.dto.response.PaymentResponse;
import com.airlinq.paymentservice.entity.Payment;

public final class PaymentMapper {
    private PaymentMapper() {
    }

    public static OrderResponse toOrder(Payment p, String gatewayKeyId) {
        return OrderResponse.builder()
                .paymentRef(p.getPaymentRef())
                .bookingRef(p.getBookingRef())
                .gateway(p.getGateway())
                .gatewayKeyId(gatewayKeyId)
                .gatewayOrderId(p.getGatewayOrderId())
                .amount(p.getAmount())
                .amountMinor(p.getAmountMinor())
                .currency(p.getCurrency())
                .status(p.getStatus())
                .build();
    }

    public static PaymentResponse toResponse(Payment p) {
        return PaymentResponse.builder()
                .paymentRef(p.getPaymentRef())
                .bookingRef(p.getBookingRef())
                .status(p.getStatus())
                .bookingOutcome(p.getBookingOutcome())
                .amount(p.getAmount())
                .currency(p.getCurrency())
                .gateway(p.getGateway())
                .gatewayOrderId(p.getGatewayOrderId())
                .gatewayPaymentId(p.getGatewayPaymentId())
                .refundId(p.getRefundId())
                .failureReason(p.getFailureReason())
                .capturedAt(p.getCapturedAt())
                .refundedAt(p.getRefundedAt())
                .createdAt(p.getCreatedAt())
                .build();
    }
}
