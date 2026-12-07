package com.airlinq.flightservice.service;

import com.airlinq.flightservice.dto.request.CreateFlightRequest;
import com.airlinq.flightservice.dto.request.FlightStatusRequest;
import com.airlinq.flightservice.dto.request.UpdateFlightRequest;
import com.airlinq.flightservice.dto.response.FlightResponse;

import java.util.List;

public interface FlightService {
    FlightResponse create(CreateFlightRequest request);
    FlightResponse getById(Long id);
    List<FlightResponse> getOwnFlights();
    FlightResponse update(Long id, UpdateFlightRequest request);
    FlightResponse changeStatus(Long id, FlightStatusRequest request);
    void delete(Long id);
}
