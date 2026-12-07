package com.airlinq.flightservice.repository;

import com.airlinq.flightservice.entity.FlightSchedule;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FlightScheduleRepository extends JpaRepository<FlightSchedule, Long> {
    List<FlightSchedule> findByFlight_AirlineIdAndStatus(Long airlineId, com.airlinq.flightservice.enums.ScheduleStatus status);
    boolean existsByFlightId(Long flightId);
}
