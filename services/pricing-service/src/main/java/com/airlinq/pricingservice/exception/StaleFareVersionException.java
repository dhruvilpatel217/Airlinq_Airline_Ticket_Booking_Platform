package com.airlinq.pricingservice.exception;

/** The client edited an older version of a fare than the one now stored (lost-update guard). */
public class StaleFareVersionException extends RuntimeException {
    public StaleFareVersionException() { super("FARE_VERSION_CONFLICT"); }
}
