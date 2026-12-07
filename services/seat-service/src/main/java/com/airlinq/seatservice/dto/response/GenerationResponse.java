package com.airlinq.seatservice.dto.response;

/** {@code alreadyGenerated = true} means nothing new was created (idempotent re-run). */
public record GenerationResponse(Long flightInstanceId, Long seatMapId, long totalSeats, long created,
                                 boolean alreadyGenerated) {
}
