package com.airlinq.bookingservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SeatInstanceResponse(Long id, Long flightInstanceId, String seatNumber, String cabinClass, String status) {
}
