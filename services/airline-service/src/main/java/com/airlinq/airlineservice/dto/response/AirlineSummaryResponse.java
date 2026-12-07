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
public class AirlineSummaryResponse {

    private Long id;
    private String name;
    private String code;
    private String icaoCode;
    private String logoUrl;
    private AirlineStatus status;
    private Long ownerId;
    private Long aircraftCount;
    private LocalDateTime createdAt;
}
