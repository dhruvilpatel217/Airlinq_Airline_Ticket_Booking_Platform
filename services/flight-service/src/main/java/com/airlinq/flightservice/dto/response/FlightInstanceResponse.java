package com.airlinq.flightservice.dto.response;

import com.airlinq.flightservice.enums.FlightInstanceStatus;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.time.LocalDate;

@Data
@Builder
public class FlightInstanceResponse {
    private Long id;
    private Long scheduleId;
    private String flightNumber;
    private LocalDate flightDate;
    private Long airlineId;
    private Long aircraftId;
    private Long originAirportId;
    private Long destinationAirportId;
    private AirlineSummaryResponse airline;
    private AirportSummaryResponse origin;
    private AirportSummaryResponse destination;
    private Instant departureUtc;
    private String departureLocal;
    private Instant arrivalUtc;
    private String arrivalLocal;
    private Integer durationMinutes;
    private FlightInstanceStatus status;
}
