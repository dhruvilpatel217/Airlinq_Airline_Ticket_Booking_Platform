package com.airlinq.seatservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AircraftResponse {
    private Long id;
    private String registrationNumber;
    private String model;
    private AirlineSummary airline;
    private List<Capacity> capacities;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class AirlineSummary {
        private Long id;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Capacity {
        private String cabinClass;
        private Integer seatCount;
    }
}
