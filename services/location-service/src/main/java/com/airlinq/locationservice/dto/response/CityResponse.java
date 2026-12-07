package com.airlinq.locationservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CityResponse {

    private Long id;
    private String name;
    private String cityCode;
    private String countryName;
    private String countryCode;
    private String stateOrRegion;
    private String timezone;
    private Double latitude;
    private Double longitude;
    private boolean active;
    private Long airportCount;
    private LocalDateTime createdAt;
}
