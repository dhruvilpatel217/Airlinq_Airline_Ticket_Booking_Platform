package com.airlinq.seatservice.enums;

/**
 * Seat instance lifecycle.
 *
 * <pre>
 *   AVAILABLE --hold--> HELD --confirm--> BOOKED
 *       ^                 |                  |
 *       |--release/expiry-|                  |
 *       |<------------- cancel --------------|
 *   AVAILABLE <--block/unblock--> BLOCKED   (owner only, e.g. broken seat, crew rest)
 * </pre>
 *
 * Every transition is a single conditional UPDATE whose WHERE clause states the allowed
 * "from" status, so an illegal or concurrent transition simply matches 0 rows.
 */
public enum SeatStatus {
    AVAILABLE,
    HELD,
    BOOKED,
    BLOCKED
}
