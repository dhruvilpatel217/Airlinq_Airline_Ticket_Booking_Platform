package com.airlinq.flightservice.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AirlineSummaryResponse {
    private Long id;
    private String name;
    private String code;
    private String logoUrl;
}
