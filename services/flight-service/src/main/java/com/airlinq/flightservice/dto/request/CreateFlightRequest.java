package com.airlinq.flightservice.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateFlightRequest {
    @NotNull @Size(min = 2, max = 10)
    private String flightNumber;
    @NotNull
    private Long originAirportId;
    @NotNull
    private Long destinationAirportId;
    @NotNull
    private Long defaultAircraftId;
}
