package com.airlinq.locationservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CityRequest {

    @NotBlank(message = "City name is required")
    private String name;

    @NotBlank(message = "City code is required")
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "City code must be exactly 3 letters")
    private String cityCode;

    @NotBlank(message = "Country name is required")
    private String countryName;

    @NotBlank(message = "Country code is required")
    @Pattern(regexp = "^[A-Za-z]{2}$", message = "Country code must be exactly 2 letters")
    private String countryCode;

    private String stateOrRegion;

    @NotBlank(message = "Timezone is required")
    private String timezone;

    private Double latitude;
    private Double longitude;
}
