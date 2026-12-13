package com.airlinq.seatservice.dto.response;

import com.airlinq.seatservice.enums.CabinClass;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatMapResponse {
    private Long id;
    private Long airlineId;
    private Long aircraftId;
    private String name;
    private Integer totalSeats;
    private List<CabinCount> cabins;
    private List<SeatResponse> seats;
    private LocalDateTime createdAt;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CabinCount {
        private CabinClass cabinClass;
        private long seatCount;
    }
}
