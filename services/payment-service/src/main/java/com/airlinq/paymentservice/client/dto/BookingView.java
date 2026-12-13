package com.airlinq.paymentservice.client.dto;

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
public class BookingView {

    private String bookingRef;
    private Long userId;
    private String status;
    private BigDecimal totalAmount;
    private String currency;
    private Instant expiresAt;
    private String paymentId;
    private boolean refundRequired;
}
