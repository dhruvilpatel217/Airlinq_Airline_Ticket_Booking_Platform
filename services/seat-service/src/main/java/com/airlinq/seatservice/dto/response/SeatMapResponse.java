package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;

import java.time.LocalDateTime;
import java.util.List;

public record SeatMapResponse(Long id, Long airlineId, Long aircraftId, String name, Integer totalSeats,
                              List<CabinCount> cabins, List<SeatResponse> seats, LocalDateTime createdAt) {

    public record CabinCount(CabinClass cabinClass, long seatCount) {
    }
}
