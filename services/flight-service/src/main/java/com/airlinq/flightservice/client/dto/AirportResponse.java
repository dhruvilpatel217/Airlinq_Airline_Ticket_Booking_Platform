package com.airlinq.flightservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AirportResponse {
    private Long id;
    private String name;
    private String iataCode;
    private String icaoCode;
    private String timezone;
    private boolean active;
    private CityResponse city;
}
