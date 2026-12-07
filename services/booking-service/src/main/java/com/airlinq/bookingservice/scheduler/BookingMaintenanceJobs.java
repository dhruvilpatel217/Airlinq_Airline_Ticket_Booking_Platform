package com.airlinq.bookingservice.scheduler;

import com.airlinq.bookingservice.config.BookingProperties;
import com.airlinq.bookingservice.entity.Booking;
import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import com.airlinq.bookingservice.repository.BookingRepository;
import com.airlinq.bookingservice.service.BookingStateStore;
import com.airlinq.bookingservice.service.RefundRequester;
import com.airlinq.bookingservice.service.SeatSync;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;

/**
 * Keeps the saga moving when the request that started it can't:
 *  - expire unpaid bookings past their deadline and release their seats
 *  - fail bookings stuck in INITIATED (the creating request crashed mid-saga) and release seats
 *  - retry seat-service calls that previously failed (seat_sync_action != NONE)
 *
 * Safe on many instances at once: every transition is a conditional UPDATE (only one instance
 * wins it) and every seat-service call is idempotent.
 */
@Component
@ConditionalOnProperty(prefix = "booking.jobs", name = "enabled", havingValue = "true", matchIfMissing = true)
public class BookingMaintenanceJobs implements SchedulingConfigurer {
    private static final Logger log = LoggerFactory.getLogger(BookingMaintenanceJobs.class);

    private final BookingRepository repository;
    private final BookingStateStore stateStore;
    private final SeatSync seatSync;
    private final RefundRequester refundRequester;
    private final BookingProperties properties;
    private final Clock clock;

    public BookingMaintenanceJobs(BookingRepository repository, BookingStateStore stateStore, SeatSync seatSync,
                                  RefundRequester refundRequester, BookingProperties properties, Clock clock) {
        this.repository = repository;
        this.stateStore = stateStore;
        this.seatSync = seatSync;
        this.refundRequester = refundRequester;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(this::runAll, properties.jobs().interval());
    }

    public void runAll() {
        try {
            int expired = expireOverdue();
            int abandoned = failStaleInitiated();
            int synced = retrySeatSync();
            int refunds = requestPendingRefunds();
            if (expired + abandoned + synced + refunds > 0) {
                log.info("Booking jobs: expired={}, abandoned={}, seatSyncRetried={}, refundsRequested={}",
                        expired, abandoned, synced, refunds);
            }
        } catch (RuntimeException failure) {
            log.error("Booking maintenance run failed; will retry next tick", failure);
        }
    }

    public int expireOverdue() {
        int count = 0;
        for (Booking booking : repository.findByStatusAndExpiresAtLessThanEqual(BookingStatus.PAYMENT_PENDING,
                clock.instant(), page())) {
            if (stateStore.markExpired(booking.getId())) {   // also sets seat_sync_action = RELEASE
                seatSync.execute(booking.getId(), booking.getBookingRef(), SeatSyncAction.RELEASE);
                count++;
            }
        }
        return count;
    }

    public int failStaleInitiated() {
        Instant cutoff = clock.instant().minus(properties.staleInitiatedAfter());
        int count = 0;
        for (Booking booking : repository.findByStatusAndCreatedAtBefore(BookingStatus.INITIATED, cutoff, page())) {
            if (stateStore.markFailed(booking.getId(), EnumSet.of(BookingStatus.INITIATED), "ABANDONED", false, SeatSyncAction.RELEASE)) {
                seatSync.execute(booking.getId(), booking.getBookingRef(), SeatSyncAction.RELEASE);
                count++;
            }
        }
        return count;
    }

    public int retrySeatSync() {
        int count = 0;
        for (Booking booking : repository.findBySeatSyncActionNot(SeatSyncAction.NONE, page())) {
            if (seatSync.execute(booking.getId(), booking.getBookingRef(), booking.getSeatSyncAction())) count++;
        }
        return count;
    }

    public int requestPendingRefunds() {
        int count = 0;
        for (Booking booking : repository.findByRefundRequiredTrueAndRefundRequestedAtIsNullAndPaymentIdIsNotNull(page())) {
            if (refundRequester.request(booking.getId(), booking.getBookingRef(), booking.getPaymentId())) count++;
        }
        return count;
    }

    private PageRequest page() {
        return PageRequest.of(0, properties.jobs().batchSize());
    }
}
