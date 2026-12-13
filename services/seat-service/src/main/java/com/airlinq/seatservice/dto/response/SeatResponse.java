package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatResponse {
    private Long id;
    private String seatNumber;
    private Integer rowNumber;
    private String columnLetter;
    private CabinClass cabinClass;
    private SeatType seatType;
    private boolean extraLegroom;
}
