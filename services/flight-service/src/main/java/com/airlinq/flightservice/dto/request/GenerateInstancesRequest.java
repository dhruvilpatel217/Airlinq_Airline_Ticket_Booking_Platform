package com.airlinq.flightservice.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

@Data
public class GenerateInstancesRequest {
    @NotNull private Long scheduleId;
    @NotNull private LocalDate fromDate;
    @NotNull private LocalDate toDate;
}
