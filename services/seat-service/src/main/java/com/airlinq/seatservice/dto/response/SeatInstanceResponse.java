package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.enums.SeatType;

/** Public view: hold reference and holder are never exposed. Status is the effective status. */
public record SeatInstanceResponse(Long id, Long flightInstanceId, String seatNumber, Integer rowNumber,
                                   CabinClass cabinClass, SeatType seatType, boolean extraLegroom,
                                   SeatStatus status) {
}
