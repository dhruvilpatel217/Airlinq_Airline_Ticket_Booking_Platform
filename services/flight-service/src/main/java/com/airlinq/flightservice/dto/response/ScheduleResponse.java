package com.airlinq.flightservice.dto.response;

import com.airlinq.flightservice.enums.ScheduleStatus;
import lombok.Builder;
import lombok.Data;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Set;

@Data
@Builder
public class ScheduleResponse {
    private Long id;
    private Long flightId;
    private String flightNumber;
    private Long aircraftId;
    private LocalTime departureTime;
    private LocalTime arrivalTime;
    private int arrivalDayOffset;
    private Set<DayOfWeek> operatingDays;
    private LocalDate validFrom;
    private LocalDate validTo;
    private ScheduleStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
