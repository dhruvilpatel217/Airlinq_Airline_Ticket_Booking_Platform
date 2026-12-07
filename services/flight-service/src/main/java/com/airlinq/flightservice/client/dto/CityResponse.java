package com.airlinq.flightservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class CityResponse {
    private Long id;
    private String name;
    private String countryCode;
}
