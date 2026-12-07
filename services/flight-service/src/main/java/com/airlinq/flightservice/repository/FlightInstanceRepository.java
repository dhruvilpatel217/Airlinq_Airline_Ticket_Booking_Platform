package com.airlinq.flightservice.repository;

import com.airlinq.flightservice.entity.FlightInstance;
import com.airlinq.flightservice.enums.FlightInstanceStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.time.LocalDate;
import java.util.List;

public interface FlightInstanceRepository extends JpaRepository<FlightInstance, Long>, JpaSpecificationExecutor<FlightInstance> {
    List<FlightInstance> findByScheduleIdAndFlightDateIn(Long scheduleId, List<LocalDate> dates);
    boolean existsByScheduleId(Long scheduleId);
    List<FlightInstance> findByScheduleId(Long scheduleId);
    List<FlightInstance> findByAirlineIdAndStatus(Long airlineId, FlightInstanceStatus status);
}
