package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.messaging.PaymentEventPublisher;
import org.springframework.stereotype.Component;

@Component
public class PaymentCapturedHandler implements OutboxHandler {
    private final PaymentEventPublisher publisher;

    public PaymentCapturedHandler(PaymentEventPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public OutboxEventType type() {
        return OutboxEventType.PAYMENT_CAPTURED;
    }

    @Override
    public void handle(Payment payment) {
        publisher.publish(OutboxEventType.PAYMENT_CAPTURED, payment, payment.getCapturedAt());
    }
}
