package com.airlinq.seatservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ReleaseSeatsRequest {
    @NotBlank
    private String holdRef;
}
