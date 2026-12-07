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
public class AirportResponse {

    private Long id;
    private String name;
    private String iataCode;
    private String icaoCode;
    private String timezone;
    private Double latitude;
    private Double longitude;
    private Integer terminalCount;
    private boolean active;
    private CitySummaryResponse city;
    private LocalDateTime createdAt;
}
