package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AvailabilityResponse {
    private Long flightInstanceId;
    private List<CabinAvailability> cabins;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CabinAvailability {
        private CabinClass cabinClass;
        private long total;
        private long available;
        private long held;
        private long booked;
        private long blocked;
        private double loadFactor;
    }
}
