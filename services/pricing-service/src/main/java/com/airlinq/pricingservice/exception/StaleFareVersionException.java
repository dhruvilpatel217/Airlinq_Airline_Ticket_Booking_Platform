package com.airlinq.pricingservice.exception;

public class StaleFareVersionException extends RuntimeException {
    public StaleFareVersionException() { super("FARE_VERSION_CONFLICT"); }
}
