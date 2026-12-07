package com.airlinq.locationservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CitySummaryResponse {

    private Long id;
    private String name;
    private String cityCode;
    private String countryName;
    private String countryCode;
}
