package com.airlinq.locationservice.service;

import com.airlinq.locationservice.dto.request.AirportRequest;
import com.airlinq.locationservice.dto.response.AirportResponse;

import java.util.List;

public interface AirportService {

    AirportResponse create(AirportRequest request);

    AirportResponse update(Long id, AirportRequest request);

    AirportResponse getById(Long id);

    List<AirportResponse> getByCityId(Long cityId);

    void delete(Long id);
}