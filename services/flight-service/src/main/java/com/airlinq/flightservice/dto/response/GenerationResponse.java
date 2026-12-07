package com.airlinq.flightservice.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class GenerationResponse {
    private Long scheduleId;
    private int generated;
    private int skipped;
    private long rangeDays;
}
