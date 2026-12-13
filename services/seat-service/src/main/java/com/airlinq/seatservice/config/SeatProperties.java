package com.airlinq.seatservice.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "seat")
public class SeatProperties {
    private Duration holdTtl = Duration.ofMinutes(10);
    private int maxSeatsPerHold = 9;
    private Sweeper sweeper = new Sweeper();

    @Getter
    @Setter
    public static class Sweeper {
        private boolean enabled = true;
        private Duration interval = Duration.ofSeconds(60);
        private Duration grace = Duration.ofMinutes(5);
    }
}
