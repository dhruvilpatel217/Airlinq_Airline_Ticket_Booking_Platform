package com.airlinq.bookingservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.List;

/** Request/response bodies of seat-service's internal inventory API. */
public final class SeatCommands {
    private SeatCommands() {
    }

    public record Hold(Long flightInstanceId, List<Long> seatInstanceIds, String holdRef, Long userId) {
    }

    public record Confirm(String holdRef, List<Long> seatInstanceIds) {
    }

    public record Release(String holdRef) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HoldResult(String holdRef, Long flightInstanceId, Instant heldUntil) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OperationResult(String holdRef, String operation, long affectedSeats) {
    }
}
