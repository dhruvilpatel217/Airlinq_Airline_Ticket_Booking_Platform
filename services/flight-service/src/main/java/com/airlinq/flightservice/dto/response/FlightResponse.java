package com.airlinq.flightservice.dto.response;

import com.airlinq.flightservice.enums.FlightStatus;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class FlightResponse {
    private Long id;
    private Long airlineId;
    private String flightNumber;
    private Long originAirportId;
    private Long destinationAirportId;
    private Long defaultAircraftId;
    private FlightStatus status;
    private boolean active;
    private AirlineSummaryResponse airline;
    private AirportSummaryResponse origin;
    private AirportSummaryResponse destination;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
