package com.airlinq.seatservice.service;

import com.airlinq.seatservice.dto.request.ConfirmSeatsRequest;
import com.airlinq.seatservice.dto.request.HoldSeatsRequest;
import com.airlinq.seatservice.dto.request.ReleaseSeatsRequest;
import com.airlinq.seatservice.dto.response.HoldResponse;
import com.airlinq.seatservice.dto.response.SeatOperationResponse;

/**
 * The inventory API booking-service drives during its saga. Every operation is idempotent so
 * booking-service can safely retry after a timeout without knowing whether the first call landed.
 */
public interface SeatHoldService {
    /** AVAILABLE -> HELD for all seats, or for none. */
    HoldResponse hold(HoldSeatsRequest request);

    /** HELD -> BOOKED for all seats of the hold, or for none. */
    SeatOperationResponse confirm(ConfirmSeatsRequest request);

    /** HELD -> AVAILABLE (booking abandoned, payment failed, booking expired). */
    SeatOperationResponse release(ReleaseSeatsRequest request);

    /** BOOKED -> AVAILABLE (confirmed booking cancelled). */
    SeatOperationResponse cancel(ReleaseSeatsRequest request);
}
