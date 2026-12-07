package com.airlinq.seatservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Data
public class ConfirmSeatsRequest {
    @NotBlank
    private String holdRef;

    /** The seats the booking expects; all of them must end up BOOKED or nothing is confirmed. */
    @NotEmpty
    private List<@NotNull Long> seatInstanceIds;
}
