package com.airlinq.seatservice.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.util.List;

/** Internal API body. Sent by booking-service; never reachable through the gateway. */
@Data
public class HoldSeatsRequest {
    @NotNull
    private Long flightInstanceId;

    /** Upper bound (seat.max-seats-per-hold) is checked in the service. */
    @NotEmpty
    private List<@NotNull Long> seatInstanceIds;

    /** The booking reference. Re-sending the same ref is an idempotent retry (and extends the hold). */
    @NotBlank
    @Pattern(regexp = "^[A-Za-z0-9-]{6,64}$")
    private String holdRef;

    @NotNull
    private Long userId;
}
