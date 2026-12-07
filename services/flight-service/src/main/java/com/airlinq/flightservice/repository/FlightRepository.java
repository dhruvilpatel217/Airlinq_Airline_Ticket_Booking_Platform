package com.airlinq.flightservice.repository;

import com.airlinq.flightservice.entity.Flight;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FlightRepository extends JpaRepository<Flight, Long> {
    List<Flight> findByAirlineIdAndActiveTrue(Long airlineId);
    Optional<Flight> findByIdAndAirlineIdAndActiveTrue(Long id, Long airlineId);
    boolean existsByAirlineIdAndFlightNumber(Long airlineId, String flightNumber);
}
