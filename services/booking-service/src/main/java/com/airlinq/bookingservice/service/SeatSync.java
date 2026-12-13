package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.client.SeatClient;
import com.airlinq.bookingservice.client.dto.SeatCommands;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class SeatSync {
    private static final Logger log = LoggerFactory.getLogger(SeatSync.class);

    private final SeatClient seatClient;
    private final BookingStateStore stateStore;

    public SeatSync(SeatClient seatClient, BookingStateStore stateStore) {
        this.seatClient = seatClient;
        this.stateStore = stateStore;
    }

    public boolean execute(Long bookingId, String bookingRef, SeatSyncAction action) {
        if (action == SeatSyncAction.NONE) return true;
        try {
            if (action == SeatSyncAction.RELEASE) seatClient.release(new SeatCommands.Release(bookingRef));
            else seatClient.cancel(new SeatCommands.Release(bookingRef));
            stateStore.clearSeatSync(bookingId, action);
            return true;
        } catch (RuntimeException failure) {
            log.warn("Seat {} for booking {} failed, will retry: {}", action, bookingRef, failure.getMessage());
            return false;
        }
    }
}
