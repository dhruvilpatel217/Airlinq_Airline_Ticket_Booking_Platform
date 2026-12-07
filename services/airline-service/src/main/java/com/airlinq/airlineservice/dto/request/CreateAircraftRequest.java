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
public class CreateAircraftRequest {

    @NotBlank(message = "Registration number is required")
    @Pattern(regexp = "^[A-Z0-9-]{4,10}$", message = "Registration number must be 4 to 10 uppercase alphanumeric characters")
    private String registrationNumber;

    @NotBlank(message = "Manufacturer is required")
    private String manufacturer;

    @NotBlank(message = "Model is required")
    private String model;

    @Builder.Default
    private AircraftStatus status = AircraftStatus.ACTIVE;

    @NotEmpty(message = "At least one cabin capacity is required")
    @Valid
    private List<AircraftCapacityItemRequest> capacities;
}
