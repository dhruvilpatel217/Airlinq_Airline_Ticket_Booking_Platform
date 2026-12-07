package com.airlinq.flightservice.dto.request;

import com.airlinq.flightservice.enums.FlightInstanceStatus;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class InstanceStatusRequest {
    @NotNull
    private FlightInstanceStatus status;
}
