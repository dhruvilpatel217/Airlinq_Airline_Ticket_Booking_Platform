package com.airlinq.seatservice.layout;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatType;

public record GeneratedSeat(String seatNumber, int rowNumber, String columnLetter, CabinClass cabinClass,
                            SeatType seatType, boolean extraLegroom) {
}
