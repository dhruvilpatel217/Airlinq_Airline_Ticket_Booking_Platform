package com.airlinq.seatservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GenerationResponse {
    private Long flightInstanceId;
    private Long seatMapId;
    private long totalSeats;
    private long created;
    private boolean alreadyGenerated;
}
