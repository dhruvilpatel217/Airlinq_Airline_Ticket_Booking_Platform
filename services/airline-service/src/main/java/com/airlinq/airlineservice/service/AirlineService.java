package com.airlinq.airlineservice.service;

import com.airlinq.airlineservice.dto.request.CreateAirlineRequest;
import com.airlinq.airlineservice.dto.request.StatusUpdateRequest;
import com.airlinq.airlineservice.dto.request.UpdateAirlineRequest;
import com.airlinq.airlineservice.dto.response.AirlineResponse;
import com.airlinq.airlineservice.dto.response.AirlineSummaryResponse;

import java.util.List;

public interface AirlineService {

    AirlineResponse create(CreateAirlineRequest request);

    AirlineResponse getById(Long id);

    AirlineResponse getOwnAirline();

    AirlineResponse update(UpdateAirlineRequest request);

    void delete(Long id);

    AirlineResponse approve(Long id, StatusUpdateRequest request);

    AirlineResponse suspend(Long id, StatusUpdateRequest request);

    AirlineResponse ban(Long id, StatusUpdateRequest request);

    List<AirlineSummaryResponse> getAllForAdmin();

    List<AirlineSummaryResponse> getApprovedDropdown();
}
