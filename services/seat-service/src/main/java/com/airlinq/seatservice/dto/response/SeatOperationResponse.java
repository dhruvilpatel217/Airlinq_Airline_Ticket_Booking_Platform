package com.airlinq.seatservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SeatOperationResponse {
    private String holdRef;
    private String operation;
    private long affectedSeats;
}
