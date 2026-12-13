package com.airlinq.bookingservice.event;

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
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BookingEvent {
    private String eventId;
    private String eventType;
    private Instant occurredAt;
    private String bookingRef;
    private Long userId;
    private String contactEmail;
    private String flightNumber;
    private Instant departureUtc;
    private BigDecimal totalAmount;
    private String currency;
    private Integer passengerCount;
    private String paymentRef;
    private Boolean refundRequired;
    private String reason;
}
