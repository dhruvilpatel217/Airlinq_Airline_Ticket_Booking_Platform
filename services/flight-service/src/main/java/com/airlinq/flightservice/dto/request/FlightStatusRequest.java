package com.airlinq.flightservice.dto.request;

import com.airlinq.flightservice.enums.FlightStatus;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class FlightStatusRequest {
    @NotNull
    private FlightStatus status;
}
