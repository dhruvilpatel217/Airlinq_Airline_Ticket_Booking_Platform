package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatType;

public record SeatResponse(Long id, String seatNumber, Integer rowNumber, String columnLetter,
                           CabinClass cabinClass, SeatType seatType, boolean extraLegroom) {
}
