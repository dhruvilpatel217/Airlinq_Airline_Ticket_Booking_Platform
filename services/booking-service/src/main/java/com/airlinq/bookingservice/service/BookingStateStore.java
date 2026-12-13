package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.enums.BookingEventType;
import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import com.airlinq.bookingservice.outbox.BookingOutbox;
import com.airlinq.bookingservice.repository.BookingRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.function.IntSupplier;

@Component
public class BookingStateStore {
    private final BookingRepository repository;
    private final BookingOutbox outbox;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public BookingStateStore(BookingRepository repository, BookingOutbox outbox, TransactionTemplate transactionTemplate,
                             Clock clock) {
        this.repository = repository;
        this.outbox = outbox;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public boolean markPaymentPending(Long id, Instant expiresAt) {
        return run(() -> repository.markPaymentPending(id, expiresAt, clock.instant(),
                BookingStatus.INITIATED, BookingStatus.PAYMENT_PENDING));
    }

    public boolean markFailed(Long id, Collection<BookingStatus> from, String reason, boolean refundRequired,
                              SeatSyncAction seatSync) {
        return transition(id, BookingEventType.BOOKING_FAILED, () -> repository.markFailed(id, EnumSet.copyOf(from),
                reason, refundRequired, seatSync, clock.instant(), BookingStatus.FAILED));
    }

    public boolean markExpired(Long id) {
        return transition(id, BookingEventType.BOOKING_EXPIRED, () -> repository.markExpired(id, clock.instant(),
                SeatSyncAction.RELEASE, BookingStatus.PAYMENT_PENDING, BookingStatus.EXPIRED));
    }

    public boolean markConfirmed(Long id, String paymentId) {
        return transition(id, BookingEventType.BOOKING_CONFIRMED, () -> repository.markConfirmed(id, paymentId,
                clock.instant(), EnumSet.of(BookingStatus.PAYMENT_PENDING, BookingStatus.EXPIRED), BookingStatus.CONFIRMED,
                SeatSyncAction.NONE));
    }

    public boolean markCancelled(Long id, Collection<BookingStatus> from, boolean refundRequired, SeatSyncAction seatSync) {
        return transition(id, BookingEventType.BOOKING_CANCELLED, () -> repository.markCancelled(id, EnumSet.copyOf(from),
                refundRequired, seatSync, clock.instant(), BookingStatus.CANCELLED));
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

    private boolean transition(Long id, BookingEventType event, IntSupplier update) {
        Boolean changed = transactionTemplate.execute(status -> {
            if (update.getAsInt() == 0) return false;
            // the bulk UPDATE cleared the persistence context, so this reads the row as just updated
            outbox.append(repository.findById(id).orElseThrow(), event);
            return true;
        });
        return Boolean.TRUE.equals(changed);
    }

    private boolean run(IntSupplier update) {
        Integer rows = transactionTemplate.execute(status -> update.getAsInt());
        return rows != null && rows > 0;
    }
}
