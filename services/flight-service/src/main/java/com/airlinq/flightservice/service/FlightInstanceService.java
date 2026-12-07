package com.airlinq.flightservice.service;

import com.airlinq.flightservice.dto.request.GenerateInstancesRequest;
import com.airlinq.flightservice.dto.request.InstanceStatusRequest;
import com.airlinq.flightservice.dto.request.SearchFlightInstanceRequest;
import com.airlinq.flightservice.dto.response.FlightInstanceResponse;
import com.airlinq.flightservice.dto.response.GenerationResponse;
import com.airlinq.flightservice.dto.response.PageResponse;

import java.util.List;

public interface FlightInstanceService {
    GenerationResponse generate(GenerateInstancesRequest request);
    FlightInstanceResponse getById(Long id);
    List<FlightInstanceResponse> getBulk(List<Long> ids);
    PageResponse<FlightInstanceResponse> search(SearchFlightInstanceRequest request);
    FlightInstanceResponse changeStatus(Long id, InstanceStatusRequest request);
    FlightInstanceResponse update(Long id, InstanceStatusRequest request);
    void delete(Long id);
}
