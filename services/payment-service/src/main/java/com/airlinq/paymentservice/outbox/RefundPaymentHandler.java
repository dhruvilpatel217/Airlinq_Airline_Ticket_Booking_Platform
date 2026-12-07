package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.PaymentStatus;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.gateway.PaymentGatewayException;
import com.airlinq.paymentservice.service.PaymentStateStore;
import org.springframework.stereotype.Component;

/**
 * Returns the money. Guarded twice against double refunds:
 *  - only one REFUND_PAYMENT event can exist per payment (unique key),
 *  - a payment already REFUND_PENDING/REFUNDED is skipped, and the gateway adapter treats
 *    "already refunded" as success (a retry after a lost response).
 */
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
            if (refund.processed()) stateStore.markRefunded(payment.getId(), refund.refundId());
            else stateStore.markRefundPending(payment.getId(), refund.refundId());
        } catch (PaymentGatewayException failure) {
            if (!failure.isRetryable()) throw new PermanentFailure(failure.getMessage());
            throw failure;
        }
    }
}
