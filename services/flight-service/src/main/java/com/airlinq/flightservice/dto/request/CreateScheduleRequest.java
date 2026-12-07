package com.airlinq.flightservice.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

@Data
public class CreateScheduleRequest {
    @NotNull private Long flightId;
    private Long aircraftId;
    @NotNull private LocalTime departureTime;
    @NotNull private LocalTime arrivalTime;
    @Min(-1) @Max(3) private int arrivalDayOffset;
    @NotEmpty private Set<DayOfWeek> operatingDays;
    @NotNull private LocalDate validFrom;
    @NotNull private LocalDate validTo;
}
