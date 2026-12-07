package com.airlinq.pricingservice.service;

import com.airlinq.pricingservice.dto.request.BaggagePolicyRequest;
import com.airlinq.pricingservice.dto.response.BaggagePolicyResponse;

public interface BaggagePolicyService {
    BaggagePolicyResponse upsert(Long fareId, BaggagePolicyRequest request);

    BaggagePolicyResponse getByFareId(Long fareId);
}
