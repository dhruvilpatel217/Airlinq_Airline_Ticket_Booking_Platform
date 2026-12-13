package com.airlinq.seatservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.util.List;

@Data
public class HoldSeatsRequest {
    @NotNull
    private Long flightInstanceId;

    @NotEmpty
    private List<@NotNull Long> seatInstanceIds;

    @NotBlank
    @Pattern(regexp = "^[A-Za-z0-9-]{6,64}$")
    private String holdRef;

    @NotNull
    private Long userId;
}
