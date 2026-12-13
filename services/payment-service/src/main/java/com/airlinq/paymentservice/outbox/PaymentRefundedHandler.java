package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.messaging.PaymentEventPublisher;
import org.springframework.stereotype.Component;

@Component
public class PaymentRefundedHandler implements OutboxHandler {
    private final PaymentEventPublisher publisher;

    public PaymentRefundedHandler(PaymentEventPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public OutboxEventType type() {
        return OutboxEventType.PAYMENT_REFUNDED;
    }

    @Override
    public void handle(Payment payment) {
        publisher.publish(OutboxEventType.PAYMENT_REFUNDED, payment, payment.getRefundedAt());
    }
}
