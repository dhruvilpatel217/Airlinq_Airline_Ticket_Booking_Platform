package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;

/**
 * One handler per event type (Strategy). Throw PermanentFailure for "retrying can never help";
 * any other exception is treated as transient and retried with backoff.
 */
public interface OutboxHandler {
    OutboxEventType type();

    void handle(Payment payment);
}
