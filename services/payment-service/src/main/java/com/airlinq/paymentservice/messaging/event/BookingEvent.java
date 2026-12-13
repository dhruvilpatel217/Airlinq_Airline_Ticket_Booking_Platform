package com.airlinq.paymentservice.messaging.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class BookingEvent {

    private String eventId;
    private String eventType;
    private Instant occurredAt;
    private String bookingRef;
    private String paymentRef;
    private Boolean refundRequired;
    private String reason;
}
