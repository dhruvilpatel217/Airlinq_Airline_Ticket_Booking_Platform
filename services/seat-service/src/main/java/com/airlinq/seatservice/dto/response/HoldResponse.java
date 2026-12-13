package com.airlinq.seatservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HoldResponse {
    private String holdRef;
    private Long flightInstanceId;
    private List<SeatInstanceResponse> seats;
    private Instant heldUntil;
}
