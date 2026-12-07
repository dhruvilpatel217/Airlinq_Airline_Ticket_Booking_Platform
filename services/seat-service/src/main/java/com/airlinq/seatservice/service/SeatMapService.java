package com.airlinq.seatservice.service;

import com.airlinq.seatservice.dto.request.CreateSeatMapRequest;
import com.airlinq.seatservice.dto.response.SeatMapResponse;

public interface SeatMapService {
    SeatMapResponse create(CreateSeatMapRequest request);

    SeatMapResponse getById(Long id);

    SeatMapResponse getByAircraftId(Long aircraftId);

    void delete(Long id);
}
