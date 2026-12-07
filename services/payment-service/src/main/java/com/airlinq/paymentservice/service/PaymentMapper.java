package com.airlinq.paymentservice.service;

import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.dto.response.PaymentResponse;
import com.airlinq.paymentservice.entity.Payment;

public final class PaymentMapper {
    private PaymentMapper() {
    }

    public static OrderResponse toOrder(Payment p, String gatewayKeyId) {
        return new OrderResponse(p.getPaymentRef(), p.getBookingRef(), p.getGateway(), gatewayKeyId,
                p.getGatewayOrderId(), p.getAmount(), p.getAmountMinor(), p.getCurrency(), p.getStatus());
    }

    public static PaymentResponse toResponse(Payment p) {
        return new PaymentResponse(p.getPaymentRef(), p.getBookingRef(), p.getStatus(), p.getBookingOutcome(),
                p.getAmount(), p.getCurrency(), p.getGateway(), p.getGatewayOrderId(), p.getGatewayPaymentId(),
                p.getRefundId(), p.getFailureReason(), p.getCapturedAt(), p.getRefundedAt(), p.getCreatedAt());
    }
}
