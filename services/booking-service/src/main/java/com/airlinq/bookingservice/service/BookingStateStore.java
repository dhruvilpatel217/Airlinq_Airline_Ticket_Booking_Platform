package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import com.airlinq.bookingservice.repository.BookingRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;

/**
 * Every booking state change, each in its own short transaction. The saga never holds a DB
 * transaction open across a network call: it commits a state, calls another service, then
 * commits the next state. Returns true if THIS call performed the transition.
 */
@Component
public class BookingStateStore {
    private final BookingRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public BookingStateStore(BookingRepository repository, TransactionTemplate transactionTemplate, Clock clock) {
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public boolean markPaymentPending(Long id, Instant expiresAt) {
        return run(() -> repository.markPaymentPending(id, expiresAt, clock.instant(),
                BookingStatus.INITIATED, BookingStatus.PAYMENT_PENDING));
    }

    public boolean markFailed(Long id, Collection<BookingStatus> from, String reason, boolean refundRequired,
                              SeatSyncAction seatSync) {
        return run(() -> repository.markFailed(id, EnumSet.copyOf(from), reason, refundRequired, seatSync,
                clock.instant(), BookingStatus.FAILED));
    }

    public boolean markExpired(Long id) {
        return run(() -> repository.markExpired(id, clock.instant(), SeatSyncAction.RELEASE,
                BookingStatus.PAYMENT_PENDING, BookingStatus.EXPIRED));
    }

    public boolean markConfirmed(Long id, String paymentId) {
        return run(() -> repository.markConfirmed(id, paymentId, clock.instant(),
                EnumSet.of(BookingStatus.PAYMENT_PENDING, BookingStatus.EXPIRED), BookingStatus.CONFIRMED,
                SeatSyncAction.NONE));
    }

    public boolean markCancelled(Long id, Collection<BookingStatus> from, boolean refundRequired, SeatSyncAction seatSync) {
        return run(() -> repository.markCancelled(id, EnumSet.copyOf(from), refundRequired, seatSync,
                clock.instant(), BookingStatus.CANCELLED));
    }

    public void setSeatSyncAndRequireRefund(Long id, SeatSyncAction action) {
        run(() -> repository.setSeatSyncAndRequireRefund(id, action, clock.instant()));
    }

    public void markRefundRequested(Long id) {
        run(() -> repository.markRefundRequested(id, clock.instant()));
    }

    public void clearSeatSync(Long id, SeatSyncAction executed) {
        run(() -> repository.clearSeatSync(id, executed, SeatSyncAction.NONE, clock.instant()));
    }

    private boolean run(java.util.function.IntSupplier update) {
        Integer rows = transactionTemplate.execute(status -> update.getAsInt());
        return rows != null && rows > 0;
    }
}
