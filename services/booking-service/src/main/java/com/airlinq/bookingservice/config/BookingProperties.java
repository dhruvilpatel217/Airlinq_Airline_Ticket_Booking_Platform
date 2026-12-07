package com.airlinq.bookingservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** Bound from the {@code booking.*} block in application.yml. */
@ConfigurationProperties(prefix = "booking")
public record BookingProperties(
        @DefaultValue("10m") Duration paymentWindow,
        @DefaultValue("9") int maxPassengers,
        @DefaultValue("2m") Duration staleInitiatedAfter,
        @DefaultValue("2h") Duration cancellationCutoff,
        @DefaultValue Jobs jobs
) {
    public record Jobs(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("30s") Duration interval,
            @DefaultValue("100") int batchSize
    ) {
    }
}
