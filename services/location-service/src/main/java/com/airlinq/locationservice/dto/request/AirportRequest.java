package com.airlinq.locationservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AirportRequest {

    @NotBlank(message = "Airport name is required")
    private String name;

    @NotBlank(message = "IATA code is required")
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "IATA code must be exactly 3 letters")
    private String iataCode;

    @Pattern(regexp = "^[A-Za-z]{4}$", message = "ICAO code must be exactly 4 letters")
    private String icaoCode;

    @NotNull(message = "City ID is required")
    private Long cityId;

    private String timezone;
    private Double latitude;
    private Double longitude;
    private Integer terminalCount;
}
