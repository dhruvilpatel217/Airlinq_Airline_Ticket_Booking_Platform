package com.airlinq.bookingservice.dto.response;

import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.PassengerType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BookingResponse {
    private String bookingRef;
    private BookingStatus status;
    private Long flightInstanceId;
    private String flightNumber;
    private Instant departureUtc;
    private String cabinClass;
    private String fareType;
    private String currency;
    private BigDecimal totalAmount;
    private Integer passengerCount;
    private List<Passenger> passengers;
    private String contactEmail;
    private String contactPhone;
    private Instant expiresAt;
    private Instant confirmedAt;
    private Instant cancelledAt;
    private String failureReason;
    private boolean refundRequired;
    private Instant createdAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Passenger {
        private String firstName;
        private String lastName;
        private PassengerType passengerType;
        private String seatNumber;
    }
}
