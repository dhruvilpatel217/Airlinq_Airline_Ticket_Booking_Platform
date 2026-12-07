package com.airlinq.pricingservice.repository;

import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareStatus;
import com.airlinq.pricingservice.enums.FareType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface FareRepository extends JpaRepository<Fare, Long> {
    boolean existsByFlightInstanceIdAndCabinClassAndFareType(Long flightInstanceId, CabinClass cabinClass, FareType fareType);

    Optional<Fare> findByIdAndAirlineId(Long id, Long airlineId);

    List<Fare> findByFlightInstanceIdAndStatus(Long flightInstanceId, FareStatus status);

    /** One query for a whole search-results page; uses idx_fare_instance_status. */
    List<Fare> findByFlightInstanceIdInAndStatus(Collection<Long> flightInstanceIds, FareStatus status);

    Page<Fare> findByAirlineId(Long airlineId, Pageable pageable);
}
