package com.airlinq.airlineservice.dto.response;

import com.airlinq.airlineservice.enums.AircraftStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AircraftResponse {

    private Long id;
    private String registrationNumber;
    private String manufacturer;
    private String model;
    private Integer totalSeats;
    private AircraftStatus status;
    private boolean active;
    private AirlineSummaryResponse airline;
    private List<AircraftCapacityResponse> capacities;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
