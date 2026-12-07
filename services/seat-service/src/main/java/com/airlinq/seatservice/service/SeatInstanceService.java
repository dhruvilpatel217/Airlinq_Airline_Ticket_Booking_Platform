package com.airlinq.seatservice.service;

import com.airlinq.seatservice.dto.request.GenerateSeatInstancesRequest;
import com.airlinq.seatservice.dto.response.AvailabilityResponse;
import com.airlinq.seatservice.dto.response.GenerationResponse;
import com.airlinq.seatservice.dto.response.SeatInstanceResponse;
import com.airlinq.seatservice.enums.CabinClass;

import java.util.List;

/** Generation and read/owner operations on seat instances. Hold/confirm live in SeatHoldService. */
public interface SeatInstanceService {
    GenerationResponse generate(GenerateSeatInstancesRequest request);

    List<SeatInstanceResponse> getForFlightInstance(Long flightInstanceId, CabinClass cabinClass);

    AvailabilityResponse getAvailability(Long flightInstanceId);

    SeatInstanceResponse getById(Long id);

    SeatInstanceResponse block(Long id);

    SeatInstanceResponse unblock(Long id);
}
