package com.airlinq.bookingservice.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PaymentEvent {
    public static final String PAYMENT_CAPTURED = "PAYMENT_CAPTURED";

    private String eventId;
    private String eventType;
    private Instant occurredAt;
    private String bookingRef;
    private String paymentRef;
    private Long userId;
    private BigDecimal amount;
    private String currency;
    private String refundId;
}
