package com.airlinq.airlineservice.dto.response;

import com.airlinq.airlineservice.enums.AirlineStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AirlineResponse {

    private Long id;
    private String name;
    private String code;
    private String icaoCode;
    private Long ownerId;
    private String logoUrl;
    private String contactEmail;
    private String contactPhone;
    private String countryCode;
    private String description;
    private AirlineStatus status;
    private String statusReason;
    private Long approvedBy;
    private Long statusChangedBy;
    private LocalDateTime statusChangedAt;
    private Long aircraftCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
