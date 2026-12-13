package com.airlinq.seatservice.service;

import com.airlinq.seatservice.dto.request.ConfirmSeatsRequest;
import com.airlinq.seatservice.dto.request.HoldSeatsRequest;
import com.airlinq.seatservice.dto.request.ReleaseSeatsRequest;
import com.airlinq.seatservice.dto.response.HoldResponse;
import com.airlinq.seatservice.dto.response.SeatOperationResponse;

public interface SeatHoldService {
    HoldResponse hold(HoldSeatsRequest request);

    SeatOperationResponse confirm(ConfirmSeatsRequest request);

    SeatOperationResponse release(ReleaseSeatsRequest request);

    SeatOperationResponse cancel(ReleaseSeatsRequest request);
}
