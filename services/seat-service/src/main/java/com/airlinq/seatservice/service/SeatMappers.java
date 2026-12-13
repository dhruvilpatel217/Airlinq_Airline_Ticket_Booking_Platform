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
        return SeatMapResponse.builder()
                .id(map.getId())
                .airlineId(map.getAirlineId())
                .aircraftId(map.getAircraftId())
                .name(map.getName())
                .totalSeats(map.getTotalSeats())
                .cabins(cabins)
                .seats(seats)
                .createdAt(map.getCreatedAt())
                .build();
    }

    public static SeatResponse toResponse(Seat seat) {
        return SeatResponse.builder()
                .id(seat.getId())
                .seatNumber(seat.getSeatNumber())
                .rowNumber(seat.getRowNumber())
                .columnLetter(seat.getColumnLetter())
                .cabinClass(seat.getCabinClass())
                .seatType(seat.getSeatType())
                .extraLegroom(seat.isExtraLegroom())
                .build();
    }

    public static SeatInstanceResponse toResponse(SeatInstance seat, Instant now) {
        return SeatInstanceResponse.builder()
                .id(seat.getId())
                .flightInstanceId(seat.getFlightInstanceId())
                .seatNumber(seat.getSeatNumber())
                .rowNumber(seat.getRowNumber())
                .cabinClass(seat.getCabinClass())
                .seatType(seat.getSeatType())
                .extraLegroom(seat.isExtraLegroom())
                .status(seat.effectiveStatus(now))
                .build();
    }
}
