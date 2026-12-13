package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;

public interface OutboxHandler {
    OutboxEventType type();

    void handle(Payment payment);
}
