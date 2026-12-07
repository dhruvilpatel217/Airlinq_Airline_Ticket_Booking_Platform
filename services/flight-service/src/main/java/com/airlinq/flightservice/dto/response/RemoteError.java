package com.airlinq.flightservice.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class RemoteError {
    private String service;
    private String code;
    private String message;
}
