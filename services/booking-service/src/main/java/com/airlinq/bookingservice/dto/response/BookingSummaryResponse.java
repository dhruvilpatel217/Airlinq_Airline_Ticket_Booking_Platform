package com.airlinq.bookingservice.dto.response;

import com.airlinq.bookingservice.enums.BookingStatus;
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
public class BookingSummaryResponse {
    private String bookingRef;
    private BookingStatus status;
    private String flightNumber;
    private Instant departureUtc;
    private String cabinClass;
    private BigDecimal totalAmount;
    private String currency;
    private Integer passengerCount;
    private Instant createdAt;
}
