package com.airlinq.pricingservice.enums;

/**
 * Stored status only. "Expired" is never stored: whether a fare can be sold right now is
 * derived from status + sale window + departure time (see Fare#isBookableAt), so no batch
 * job is needed to flip rows.
 */
public enum FareStatus {
    ACTIVE,
    INACTIVE
}
