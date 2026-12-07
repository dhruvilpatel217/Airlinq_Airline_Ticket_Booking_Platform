package com.airlinq.flightservice.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AirportSummaryResponse {
    private Long id;
    private String iataCode;
    private String name;
    private String city;
    private String timezone;
}
