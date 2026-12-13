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

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Jobs {
        private boolean enabled = true;
        private Duration interval = Duration.ofSeconds(30);
        private int batchSize = 100;
    }
}
