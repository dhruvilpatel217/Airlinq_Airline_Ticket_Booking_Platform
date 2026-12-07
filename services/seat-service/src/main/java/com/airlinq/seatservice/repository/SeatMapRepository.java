package com.airlinq.seatservice.repository;

import com.airlinq.seatservice.entity.SeatMap;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SeatMapRepository extends JpaRepository<SeatMap, Long> {
    boolean existsByAircraftId(Long aircraftId);

    Optional<SeatMap> findByIdAndAirlineId(Long id, Long airlineId);

    /** Loads the map and its seats in one query (no lazy loading outside a transaction). */
    @EntityGraph(attributePaths = "seats")
    Optional<SeatMap> findWithSeatsById(Long id);

    @EntityGraph(attributePaths = "seats")
    Optional<SeatMap> findWithSeatsByAircraftId(Long aircraftId);
}
