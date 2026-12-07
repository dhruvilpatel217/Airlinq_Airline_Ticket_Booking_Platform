package com.airlinq.pricingservice.controller;

import com.airlinq.pricingservice.dto.request.BaggagePolicyRequest;
import com.airlinq.pricingservice.dto.response.BaggagePolicyResponse;
import com.airlinq.pricingservice.service.BaggagePolicyService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** A fare has exactly one baggage policy, so it is modelled as a sub-resource of the fare. */
@RestController
@RequestMapping("/api/fares/{fareId}/baggage-policy")
public class BaggagePolicyController {
    private final BaggagePolicyService policyService;

    public BaggagePolicyController(BaggagePolicyService policyService) { this.policyService = policyService; }

    @PutMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public BaggagePolicyResponse upsert(@PathVariable Long fareId, @Valid @RequestBody BaggagePolicyRequest request) {
        return policyService.upsert(fareId, request);
    }

    @GetMapping
    public BaggagePolicyResponse get(@PathVariable Long fareId) { return policyService.getByFareId(fareId); }
}
