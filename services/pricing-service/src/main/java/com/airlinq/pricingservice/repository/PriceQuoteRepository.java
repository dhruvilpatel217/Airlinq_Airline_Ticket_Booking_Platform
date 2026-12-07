package com.airlinq.pricingservice.repository;

import com.airlinq.pricingservice.entity.PriceQuote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PriceQuoteRepository extends JpaRepository<PriceQuote, Long> {
    Optional<PriceQuote> findByQuoteRef(String quoteRef);
}
