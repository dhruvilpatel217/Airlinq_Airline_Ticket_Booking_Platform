package com.airlinq.paymentservice.messaging.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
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
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class PaymentEvent {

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
