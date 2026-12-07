package com.airlinq.flightservice.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class UpdateFlightRequest {
    @NotNull
    private Long defaultAircraftId;
}
