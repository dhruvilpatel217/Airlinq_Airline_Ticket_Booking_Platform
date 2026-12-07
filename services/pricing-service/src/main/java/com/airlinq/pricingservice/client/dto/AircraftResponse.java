package com.airlinq.pricingservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class AircraftResponse {
    private Long id;
    private String registrationNumber;
    private List<Capacity> capacities;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Capacity {
        private String cabinClass;
        private Integer seatCount;
    }
}
