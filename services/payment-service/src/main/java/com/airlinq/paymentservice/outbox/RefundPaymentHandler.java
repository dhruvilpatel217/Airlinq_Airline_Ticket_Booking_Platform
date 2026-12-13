package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.PaymentStatus;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.gateway.PaymentGatewayException;
import com.airlinq.paymentservice.service.PaymentStateStore;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

@Component
public class RefundPaymentHandler implements OutboxHandler {
    private final PaymentGateway gateway;
    private final PaymentStateStore stateStore;
    private final OutboxRelay relay;

    public RefundPaymentHandler(PaymentGateway gateway, PaymentStateStore stateStore, @Lazy OutboxRelay relay) {
        this.gateway = gateway;
        this.stateStore = stateStore;
        this.relay = relay;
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
            if (!refund.isProcessed()) {
                stateStore.markRefundPending(payment.getId(), refund.getRefundId());
            } else if (stateStore.markRefunded(payment.getId(), refund.getRefundId())) {
                relay.deliverNow(payment.getId(), OutboxEventType.PAYMENT_REFUNDED);
            }
        } catch (PaymentGatewayException failure) {
            if (!failure.isRetryable()) throw new PermanentFailure(failure.getMessage());
            throw failure;
        }
    }
}
