package com.airlinq.flightservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AirlineResponse {
    private Long id;
    private String name;
    private String code;
    private String logoUrl;
    private String status;
}
