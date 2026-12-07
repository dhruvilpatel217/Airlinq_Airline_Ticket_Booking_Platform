package com.airlinq.locationservice.service;

import com.airlinq.locationservice.dto.request.CityRequest;
import com.airlinq.locationservice.dto.response.CityResponse;
import com.airlinq.locationservice.dto.response.PageResponse;
import org.springframework.data.domain.Pageable;

public interface CityService {

    CityResponse create(CityRequest request);

    CityResponse update(Long id, CityRequest request);

    CityResponse getById(Long id);

    // The Pageable parameter contains:
    // page number
    // page size
    // sorting information
    PageResponse<CityResponse> getAll(Pageable pageable);

    PageResponse<CityResponse> getByCountry(
            String countryCode,
            Pageable pageable
    );

    boolean existsByCityCode(String cityCode); 

    void delete(Long id);
}