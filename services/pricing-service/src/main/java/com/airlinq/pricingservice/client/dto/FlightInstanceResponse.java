package com.airlinq.pricingservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.time.Instant;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class FlightInstanceResponse {
    private Long id;
    private String flightNumber;
    private Long airlineId;
    private Long aircraftId;
    private Instant departureUtc;
    private String status;

    /** Only these statuses can still be sold. */
    public boolean isSellable() {
        return "SCHEDULED".equalsIgnoreCase(status) || "DELAYED".equalsIgnoreCase(status);
    }
}
