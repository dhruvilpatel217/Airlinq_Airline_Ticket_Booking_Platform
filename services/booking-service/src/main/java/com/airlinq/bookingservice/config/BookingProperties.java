package com.airlinq.bookingservice.config;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "booking")
@Getter
@Setter
@NoArgsConstructor
public class BookingProperties {
    private Duration paymentWindow = Duration.ofMinutes(10);
    private int maxPassengers = 9;
    private Duration staleInitiatedAfter = Duration.ofMinutes(2);
    private Duration cancellationCutoff = Duration.ofHours(2);
    private Jobs jobs = new Jobs();
    private Outbox outbox = new Outbox();

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Jobs {
        private boolean enabled = true;
        private Duration interval = Duration.ofSeconds(30);
        private int batchSize = 100;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Outbox {
        private boolean enabled = true;
        private Duration interval = Duration.ofSeconds(1);
        private int batchSize = 50;
        private int maxAttempts = 30;
        private Duration lease = Duration.ofSeconds(30);
        private Duration sendTimeout = Duration.ofSeconds(10);
        private Duration baseBackoff = Duration.ofSeconds(1);
        private Duration maxBackoff = Duration.ofMinutes(5);
    }
}
