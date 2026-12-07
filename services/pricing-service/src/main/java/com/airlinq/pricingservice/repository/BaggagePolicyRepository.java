package com.airlinq.pricingservice.repository;

import com.airlinq.pricingservice.entity.BaggagePolicy;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BaggagePolicyRepository extends JpaRepository<BaggagePolicy, Long> {
    Optional<BaggagePolicy> findByFareId(Long fareId);
}
