package com.airlinq.airlineservice.service;

import com.airlinq.airlineservice.dto.request.CreateAircraftRequest;
import com.airlinq.airlineservice.dto.request.UpdateAircraftRequest;
import com.airlinq.airlineservice.dto.response.AircraftResponse;

import java.util.List;

public interface AircraftService {

    AircraftResponse create(CreateAircraftRequest request);

    AircraftResponse getById(Long id);

    List<AircraftResponse> getAllForOwner();

    AircraftResponse update(Long id, UpdateAircraftRequest request);

    void delete(Long id);
}
