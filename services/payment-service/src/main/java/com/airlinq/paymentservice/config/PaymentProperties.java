package com.airlinq.paymentservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/** Bound from the {@code payment.*} block in application.yml. Secrets come from env vars only. */
@ConfigurationProperties(prefix = "payment")
public record PaymentProperties(
        @DefaultValue("fake") String gateway,
        @DefaultValue Razorpay razorpay,
        @DefaultValue Outbox outbox
) {
    public record Razorpay(
            @DefaultValue("") String keyId,
            @DefaultValue("") String keySecret,
            @DefaultValue("") String webhookSecret,
            @DefaultValue("https://api.razorpay.com/v1") String baseUrl
    ) {
    }

    public record Outbox(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("5s") Duration interval,
            @DefaultValue("20") int batchSize,
            @DefaultValue("12") int maxAttempts,
            @DefaultValue("30s") Duration lease,
            @DefaultValue("5s") Duration baseBackoff,
            @DefaultValue("10m") Duration maxBackoff
    ) {
    }
}
