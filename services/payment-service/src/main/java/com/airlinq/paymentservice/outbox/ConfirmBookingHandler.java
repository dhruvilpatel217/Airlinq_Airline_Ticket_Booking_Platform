package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.client.BookingClient;
import com.airlinq.paymentservice.client.dto.ConfirmBookingCommand;
import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.exception.DownstreamConflictException;
import com.airlinq.paymentservice.exception.ResourceNotFoundException;
import com.airlinq.paymentservice.service.PaymentStateStore;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * Tells booking-service the money is captured.
 *  200                          -> outcome CONFIRMED
 *  409 + refundRequired = true  -> outcome REJECTED, queue a refund (booking can't take the money)
 *  404 / other 409              -> permanent (dead-letter, needs a human)
 *  5xx / timeout                -> thrown as-is: the relay retries with backoff
 * Safe to repeat: booking-service treats a repeated confirm with the same paymentRef as a no-op.
 */
@Component
public class ConfirmBookingHandler implements OutboxHandler {
    private final BookingClient bookingClient;
    private final PaymentStateStore stateStore;
    private final OutboxRelay relay;

    public ConfirmBookingHandler(BookingClient bookingClient, PaymentStateStore stateStore, @Lazy OutboxRelay relay) {
        this.bookingClient = bookingClient;
        this.stateStore = stateStore;
        this.relay = relay;
    }

    @Override
    public OutboxEventType type() {
        return OutboxEventType.CONFIRM_BOOKING;
    }

    @Override
    public void handle(Payment payment) {
        try {
            bookingClient.confirm(payment.getBookingRef(), new ConfirmBookingCommand(payment.getPaymentRef(), payment.getAmount()));
            stateStore.setBookingOutcome(payment.getId(), BookingOutcome.CONFIRMED);
        } catch (DownstreamConflictException rejected) {
            if (!"true".equals(rejected.getDetails().get("refundRequired"))) {
                throw new PermanentFailure("BOOKING_REJECTED_PAYMENT: " + rejected.code());
            }
            stateStore.setBookingOutcome(payment.getId(), BookingOutcome.REJECTED);
            stateStore.enqueueRefund(payment.getId());
            relay.deliverNow(payment.getId(), OutboxEventType.REFUND_PAYMENT);
        } catch (ResourceNotFoundException missing) {
            throw new PermanentFailure("BOOKING_NOT_FOUND");
        }
    }
}
