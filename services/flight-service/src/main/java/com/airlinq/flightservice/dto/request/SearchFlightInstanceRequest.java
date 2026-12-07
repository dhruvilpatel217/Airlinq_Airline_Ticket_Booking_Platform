package com.airlinq.flightservice.dto.request;

import com.airlinq.flightservice.enums.FlightInstanceStatus;
import lombok.Data;

import java.time.LocalDate;

@Data
public class SearchFlightInstanceRequest {
    private Long originAirportId;
    private Long destinationAirportId;
    private LocalDate date;
    private Long airlineId;
    private FlightInstanceStatus status;
    private String cabinClass;
    private int page = 0;
    private int size = 20;
}
