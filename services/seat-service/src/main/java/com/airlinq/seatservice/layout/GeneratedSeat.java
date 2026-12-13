package com.airlinq.seatservice.layout;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatType;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class GeneratedSeat {
    private final String seatNumber;
    private final int rowNumber;
    private final String columnLetter;
    private final CabinClass cabinClass;
    private final SeatType seatType;
    private final boolean extraLegroom;
}
