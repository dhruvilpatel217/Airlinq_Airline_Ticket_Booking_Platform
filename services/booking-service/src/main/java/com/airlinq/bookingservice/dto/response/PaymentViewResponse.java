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
public class PaymentViewResponse {
    private String bookingRef;
    private Long userId;
    private BookingStatus status;
    private BigDecimal totalAmount;
    private String currency;
    private Instant expiresAt;
    private String paymentId;
    private boolean refundRequired;
}
