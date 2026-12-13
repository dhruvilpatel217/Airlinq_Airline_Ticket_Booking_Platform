package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.enums.SeatType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatInstanceResponse {
    private Long id;
    private Long flightInstanceId;
    private String seatNumber;
    private Integer rowNumber;
    private CabinClass cabinClass;
    private SeatType seatType;
    private boolean extraLegroom;
    private SeatStatus status;
}
