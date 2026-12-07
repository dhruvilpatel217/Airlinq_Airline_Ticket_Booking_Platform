package com.airlinq.seatservice.dto.response;

import java.time.Instant;
import java.util.List;

public record HoldResponse(String holdRef, Long flightInstanceId, List<SeatInstanceResponse> seats, Instant heldUntil) {
}
