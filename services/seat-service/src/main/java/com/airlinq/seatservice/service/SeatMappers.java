package com.airlinq.seatservice.service;

import com.airlinq.seatservice.dto.response.SeatInstanceResponse;
import com.airlinq.seatservice.dto.response.SeatMapResponse;
import com.airlinq.seatservice.dto.response.SeatResponse;
import com.airlinq.seatservice.entity.Seat;
import com.airlinq.seatservice.entity.SeatInstance;
import com.airlinq.seatservice.entity.SeatMap;
import com.airlinq.seatservice.enums.CabinClass;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public final class SeatMappers {
    private SeatMappers() {
    }

    public static SeatMapResponse toResponse(SeatMap map) {
        Map<CabinClass, Long> counts = map.getSeats().stream()
                .collect(Collectors.groupingBy(Seat::getCabinClass, () -> new EnumMap<>(CabinClass.class), Collectors.counting()));
        List<SeatMapResponse.CabinCount> cabins = counts.entrySet().stream()
                .map(entry -> new SeatMapResponse.CabinCount(entry.getKey(), entry.getValue())).toList();
        List<SeatResponse> seats = map.getSeats().stream().map(SeatMappers::toResponse).toList();
        return new SeatMapResponse(map.getId(), map.getAirlineId(), map.getAircraftId(), map.getName(),
                map.getTotalSeats(), cabins, seats, map.getCreatedAt());
    }

    public static SeatResponse toResponse(Seat seat) {
        return new SeatResponse(seat.getId(), seat.getSeatNumber(), seat.getRowNumber(), seat.getColumnLetter(),
                seat.getCabinClass(), seat.getSeatType(), seat.isExtraLegroom());
    }

    public static SeatInstanceResponse toResponse(SeatInstance seat, Instant now) {
        return new SeatInstanceResponse(seat.getId(), seat.getFlightInstanceId(), seat.getSeatNumber(),
                seat.getRowNumber(), seat.getCabinClass(), seat.getSeatType(), seat.isExtraLegroom(),
                seat.effectiveStatus(now));
    }
}
