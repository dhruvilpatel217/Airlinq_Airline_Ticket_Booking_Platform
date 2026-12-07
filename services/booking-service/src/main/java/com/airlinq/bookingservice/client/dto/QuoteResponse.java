package com.airlinq.bookingservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/** pricing-service quote: the frozen price this booking will charge. */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class QuoteResponse {
    private String quoteId;
    private Long fareId;
    private Long flightInstanceId;
    private String flightNumber;
    private String cabinClass;
    private String fareType;
    private String currency;
    private Integer passengerCount;
    private BigDecimal totalAmount;
    private Instant expiresAt;
    private boolean expired;
}
