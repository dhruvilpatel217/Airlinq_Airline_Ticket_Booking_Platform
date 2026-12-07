package com.airlinq.bookingservice.enums;

/**
 * A seat-service call this booking still owes. Written in the SAME update as the status change
 * that requires it (e.g. CANCELLED + CANCEL), then executed, then cleared. If the call fails or
 * the process dies in between, BookingMaintenanceJobs retries until seat-service has done it.
 * This is the transactional-outbox idea applied to one column.
 */
public enum SeatSyncAction {
    NONE,
    /** HELD -> AVAILABLE in seat-service */
    RELEASE,
    /** BOOKED -> AVAILABLE in seat-service */
    CANCEL
}
