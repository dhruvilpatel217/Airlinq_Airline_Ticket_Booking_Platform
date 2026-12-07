package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.client.PaymentClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Asks payment-service to refund a cancelled, paid booking. The obligation itself is already
 * persisted (refund_required = true, refund_requested_at = NULL), so a failure here only means
 * the maintenance job asks again later. payment-service dedupes, so asking twice is harmless.
 */
@Component
public class RefundRequester {
    private static final Logger log = LoggerFactory.getLogger(RefundRequester.class);

    private final PaymentClient paymentClient;
    private final BookingStateStore stateStore;

    public RefundRequester(PaymentClient paymentClient, BookingStateStore stateStore) {
        this.paymentClient = paymentClient;
        this.stateStore = stateStore;
    }

    public boolean request(Long bookingId, String bookingRef, String paymentRef) {
        try {
            paymentClient.requestRefund(new PaymentClient.RefundCommand(bookingRef, paymentRef));
            stateStore.markRefundRequested(bookingId);
            return true;
        } catch (RuntimeException failure) {
            log.warn("Refund request for booking {} failed, will retry: {}", bookingRef, failure.getMessage());
            return false;
        }
    }
}
