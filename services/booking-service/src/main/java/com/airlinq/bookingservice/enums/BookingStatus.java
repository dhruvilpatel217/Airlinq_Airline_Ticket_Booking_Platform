package com.airlinq.bookingservice.enums;

/**
 * Booking lifecycle (orchestrated saga).
 *
 * <pre>
 *  INITIATED ──seats held──> PAYMENT_PENDING ──payment confirmed──> CONFIRMED ──cancel──> CANCELLED
 *     │                         │       │                                ^
 *     │ seats taken / error     │ cancel│ payment window passed          │ late payment, seats re-held
 *     v                         v       v                                │
 *   FAILED                  CANCELLED  EXPIRED ──────────────────────────┘
 * </pre>
 *
 * Every transition is a conditional UPDATE ("... WHERE status IN (allowed from-states)"), so two
 * actors racing (payment confirm vs expiry job vs user cancel) can never both win.
 */
public enum BookingStatus {
    INITIATED,
    PAYMENT_PENDING,
    CONFIRMED,
    EXPIRED,
    CANCELLED,
    FAILED
}
