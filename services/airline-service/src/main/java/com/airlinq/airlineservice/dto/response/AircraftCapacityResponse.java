package com.airlinq.airlineservice.dto.response;

import com.airlinq.airlineservice.enums.CabinClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AircraftCapacityResponse {

    private CabinClass cabinClass;
    private Integer seatCount;
}
