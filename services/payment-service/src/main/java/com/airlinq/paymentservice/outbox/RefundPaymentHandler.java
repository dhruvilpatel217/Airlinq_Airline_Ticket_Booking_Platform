package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.PaymentStatus;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.gateway.PaymentGatewayException;
import com.airlinq.paymentservice.service.PaymentStateStore;
import org.springframework.stereotype.Component;

@Component
public class RefundPaymentHandler implements OutboxHandler {
    private final PaymentGateway gateway;
    private final PaymentStateStore stateStore;

    public RefundPaymentHandler(PaymentGateway gateway, PaymentStateStore stateStore) {
        this.gateway = gateway;
        this.stateStore = stateStore;
    }

    @Override
    public OutboxEventType type() {
        return OutboxEventType.REFUND_PAYMENT;
    }

    @Override
    public void handle(Payment payment) {
        if (payment.getStatus() == PaymentStatus.REFUNDED || payment.getStatus() == PaymentStatus.REFUND_PENDING) return;
        if (payment.getStatus() != PaymentStatus.CAPTURED) throw new PermanentFailure("NOT_REFUNDABLE_" + payment.getStatus());
        try {
            PaymentGateway.GatewayRefund refund = gateway.refund(payment.getGatewayPaymentId(), payment.getAmountMinor(), payment.getPaymentRef());
            if (refund.isProcessed()) stateStore.markRefunded(payment.getId(), refund.getRefundId());
            else stateStore.markRefundPending(payment.getId(), refund.getRefundId());
        } catch (PaymentGatewayException failure) {
            if (!failure.isRetryable()) throw new PermanentFailure(failure.getMessage());
            throw failure;
        }
    }
}
