package com.airlinq.paymentservice.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "payment")
public class PaymentProperties {

    private String gateway = "fake";
    private Razorpay razorpay = new Razorpay();
    private Outbox outbox = new Outbox();

    @Getter
    @Setter
    public static class Razorpay {
        private String keyId = "";
        private String keySecret = "";
        private String webhookSecret = "";
        private String baseUrl = "https://api.razorpay.com/v1";
    }

    @Getter
    @Setter
    public static class Outbox {
        private boolean enabled = true;
        private Duration interval = Duration.ofSeconds(5);
        private int batchSize = 20;
        private int maxAttempts = 12;
        private Duration lease = Duration.ofSeconds(30);
        private Duration baseBackoff = Duration.ofSeconds(5);
        private Duration maxBackoff = Duration.ofMinutes(10);
    }
}
