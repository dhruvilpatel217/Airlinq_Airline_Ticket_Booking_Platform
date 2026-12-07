package com.airlinq.locationservice.repository;

import com.airlinq.locationservice.entities.Airport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AirportRepository extends JpaRepository<Airport, Long> {

    Optional<Airport> findByIataCode(String iataCode);

    boolean existsByIataCode(String iataCode);

    boolean existsByIataCodeAndIdNot(String iataCode, Long id);

    List<Airport> findByCityId(Long cityId);

    List<Airport> findByCityIdAndActiveTrue(Long cityId);

    long countByCityId(Long cityId);

    //This checks if a city still has at least one airport.
    boolean existsByCityId(Long cityId);
}
