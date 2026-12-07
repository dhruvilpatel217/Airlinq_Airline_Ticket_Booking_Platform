package com.airlinq.pricingservice.service;

import com.airlinq.pricingservice.dto.request.CreateFareRequest;
import com.airlinq.pricingservice.dto.request.UpdateFareRequest;
import com.airlinq.pricingservice.dto.response.FareResponse;
import com.airlinq.pricingservice.dto.response.LowestFareResponse;
import com.airlinq.pricingservice.dto.response.PageResponse;
import com.airlinq.pricingservice.enums.CabinClass;

import java.util.List;

public interface FareService {
    FareResponse create(CreateFareRequest request);

    FareResponse update(Long id, UpdateFareRequest request);

    void deactivate(Long id);

    FareResponse getById(Long id);

    List<FareResponse> getBookableFares(Long flightInstanceId, CabinClass cabinClass);

    List<LowestFareResponse> getLowestFares(List<Long> flightInstanceIds, CabinClass cabinClass);

    PageResponse<FareResponse> getOwnFares(int page, int size);
}
