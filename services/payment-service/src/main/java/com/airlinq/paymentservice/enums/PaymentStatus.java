package com.airlinq.paymentservice.enums;

/**
 * <pre>
 * CREATED ──captured (verify or webhook)──> CAPTURED ──refund──> REFUND_PENDING ──refund.processed──> REFUNDED
 *    │                                          └──────────────── refund processed instantly ────────────^
 *    └──payment.failed──> FAILED
 * </pre>
 * Transitions are conditional UPDATEs, so the checkout callback and the webhook (which race
 * for the same payment) can only capture it once.
 */
public enum PaymentStatus {
    CREATED,
    CAPTURED,
    FAILED,
    REFUND_PENDING,
    REFUNDED
}
