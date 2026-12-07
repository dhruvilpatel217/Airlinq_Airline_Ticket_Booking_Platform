package com.airlinq.seatservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** Bound from the {@code seat.*} block in application.yml. */
@ConfigurationProperties(prefix = "seat")
public record SeatProperties(
        @DefaultValue("10m") Duration holdTtl,
        @DefaultValue("9") int maxSeatsPerHold,
        @DefaultValue Sweeper sweeper
) {
    public record Sweeper(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("60s") Duration interval,
            @DefaultValue("5m") Duration grace
    ) {
    }
}
