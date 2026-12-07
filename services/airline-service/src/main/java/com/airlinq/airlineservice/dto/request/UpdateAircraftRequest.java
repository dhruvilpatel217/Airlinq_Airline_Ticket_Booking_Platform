package com.airlinq.airlineservice.dto.request;

import com.airlinq.airlineservice.enums.AircraftStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateAircraftRequest {

    @NotBlank(message = "Manufacturer is required")
    private String manufacturer;

    @NotBlank(message = "Model is required")
    private String model;

    private AircraftStatus status;

    @NotEmpty(message = "At least one cabin capacity is required")
    @Valid
    private List<AircraftCapacityItemRequest> capacities;
}
