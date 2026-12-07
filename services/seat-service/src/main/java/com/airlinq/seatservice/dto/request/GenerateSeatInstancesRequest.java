package com.airlinq.seatservice.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class GenerateSeatInstancesRequest {
    @NotNull
    private Long flightInstanceId;
}
