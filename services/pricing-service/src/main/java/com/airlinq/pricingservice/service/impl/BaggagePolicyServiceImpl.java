package com.airlinq.pricingservice.service.impl;

import com.airlinq.pricingservice.client.dto.AirlineResponse;
import com.airlinq.pricingservice.dto.request.BaggagePolicyRequest;
import com.airlinq.pricingservice.dto.response.BaggagePolicyResponse;
import com.airlinq.pricingservice.entity.BaggagePolicy;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.exception.DuplicateResourceException;
import com.airlinq.pricingservice.exception.ResourceNotFoundException;
import com.airlinq.pricingservice.repository.BaggagePolicyRepository;
import com.airlinq.pricingservice.service.AirlineOwnership;
import com.airlinq.pricingservice.service.BaggagePolicyService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;

@Service
public class BaggagePolicyServiceImpl implements BaggagePolicyService {
    private final BaggagePolicyRepository policyRepository;
    private final AirlineOwnership ownership;
    private final TransactionTemplate transactionTemplate;

    public BaggagePolicyServiceImpl(BaggagePolicyRepository policyRepository, AirlineOwnership ownership,
                                    TransactionTemplate transactionTemplate) {
        this.policyRepository = policyRepository;
        this.ownership = ownership;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * PUT = create-or-replace, so the call is idempotent: sending the same body twice leaves
     * the same state. If two first-time PUTs race, the unique key on fare_id lets exactly one
     * insert win and the other gets 409 (a retry then succeeds as an update).
     */
    @Override
    public BaggagePolicyResponse upsert(Long fareId, BaggagePolicyRequest request) {
        AirlineResponse airline = ownership.ownerAirline();
        try {
            return transactionTemplate.execute(status -> {
                Fare fare = ownership.ownedFare(fareId, airline.getId());
                BaggagePolicy policy = policyRepository.findByFareId(fare.getId()).orElseGet(() -> {
                    BaggagePolicy created = new BaggagePolicy();
                    created.setFare(fare);
                    return created;
                });
                policy.setCabinBagPieces(request.getCabinBagPieces());
                policy.setCabinBagMaxKg(request.getCabinBagMaxKg());
                policy.setCheckedBagPieces(request.getCheckedBagPieces());
                policy.setCheckedBagMaxKg(request.getCheckedBagMaxKg());
                policy.setExtraBagFee(request.getExtraBagFee() == null ? BigDecimal.ZERO : request.getExtraBagFee());
                policy.setNotes(request.getNotes());
                return toResponse(policyRepository.saveAndFlush(policy), fare.getId());
            });
        } catch (DataIntegrityViolationException race) {
            throw new DuplicateResourceException("BAGGAGE_POLICY_ALREADY_EXISTS");
        }
    }

    @Override
    public BaggagePolicyResponse getByFareId(Long fareId) {
        return policyRepository.findByFareId(fareId)
                .map(policy -> toResponse(policy, fareId))
                .orElseThrow(() -> new ResourceNotFoundException("BAGGAGE_POLICY_NOT_FOUND"));
    }

    private static BaggagePolicyResponse toResponse(BaggagePolicy policy, Long fareId) {
        return BaggagePolicyResponse.builder()
                .id(policy.getId()).fareId(fareId)
                .cabinBagPieces(policy.getCabinBagPieces()).cabinBagMaxKg(policy.getCabinBagMaxKg())
                .checkedBagPieces(policy.getCheckedBagPieces()).checkedBagMaxKg(policy.getCheckedBagMaxKg())
                .extraBagFee(policy.getExtraBagFee()).notes(policy.getNotes()).version(policy.getVersion())
                .createdAt(policy.getCreatedAt()).updatedAt(policy.getUpdatedAt()).build();
    }
}
