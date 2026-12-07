package com.airlinq.paymentservice.service;

import com.airlinq.paymentservice.entity.OutboxEvent;
import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.PaymentStatus;
import com.airlinq.paymentservice.repository.OutboxEventRepository;
import com.airlinq.paymentservice.repository.PaymentRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;

/** Every payment state change, each in its own short transaction (never across a network call). */
@Component
public class PaymentStateStore {
    private final PaymentRepository payments;
    private final OutboxEventRepository outbox;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public PaymentStateStore(PaymentRepository payments, OutboxEventRepository outbox,
                             TransactionTemplate transactionTemplate, Clock clock) {
        this.payments = payments;
        this.outbox = outbox;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    /**
     * THE transactional-outbox write: the capture and the obligation to tell booking-service
     * commit together or not at all.
     *
     * @return true if this call captured the payment (false = someone already did)
     */
    public boolean captureAndEnqueueConfirm(Long paymentId, String gatewayPaymentId) {
        Boolean captured = transactionTemplate.execute(status -> {
            Instant now = clock.instant();
            int rows = payments.markCaptured(paymentId, gatewayPaymentId, now,
                    EnumSet.of(PaymentStatus.CREATED, PaymentStatus.FAILED), PaymentStatus.CAPTURED);
            if (rows == 0) return false;
            outbox.save(newEvent(paymentId, OutboxEventType.CONFIRM_BOOKING, now));
            return true;
        });
        return Boolean.TRUE.equals(captured);
    }

    public boolean markFailed(Long paymentId, String reason) {
        Integer rows = transactionTemplate.execute(status -> payments.markFailed(paymentId, reason, clock.instant(),
                PaymentStatus.CREATED, PaymentStatus.FAILED));
        return rows != null && rows > 0;
    }

    /** Idempotent: at most one refund event per payment (unique (payment_id, event_type)). */
    public void enqueueRefund(Long paymentId) {
        if (outbox.findByPaymentIdAndEventType(paymentId, OutboxEventType.REFUND_PAYMENT).isPresent()) return;
        try {
            transactionTemplate.executeWithoutResult(status ->
                    outbox.save(newEvent(paymentId, OutboxEventType.REFUND_PAYMENT, clock.instant())));
        } catch (DataIntegrityViolationException alreadyQueued) {
            // a concurrent request queued it first: same outcome
        }
    }

    public void setBookingOutcome(Long paymentId, BookingOutcome outcome) {
        transactionTemplate.executeWithoutResult(status -> payments.setBookingOutcome(paymentId, outcome, clock.instant()));
    }

    public void markRefunded(Long paymentId, String refundId) {
        transactionTemplate.executeWithoutResult(status -> payments.markRefunded(paymentId, refundId, clock.instant(),
                EnumSet.of(PaymentStatus.CAPTURED, PaymentStatus.REFUND_PENDING), PaymentStatus.REFUNDED));
    }

    public void markRefundPending(Long paymentId, String refundId) {
        transactionTemplate.executeWithoutResult(status -> payments.markRefundPending(paymentId, refundId, clock.instant(),
                PaymentStatus.CAPTURED, PaymentStatus.REFUND_PENDING));
    }

    private static OutboxEvent newEvent(Long paymentId, OutboxEventType type, Instant now) {
        OutboxEvent event = new OutboxEvent();
        event.setPaymentId(paymentId);
        event.setEventType(type);
        event.setNextAttemptAt(now);
        event.setCreatedAt(now);
        return event;
    }
}
