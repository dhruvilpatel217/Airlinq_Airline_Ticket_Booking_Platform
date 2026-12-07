package com.airlinq.flightservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AircraftResponse {
    private Long id;
    private String registrationNumber;
    private String manufacturer;
    private String model;
    private Long airlineId;
    private AirlineResponse airline;
}
