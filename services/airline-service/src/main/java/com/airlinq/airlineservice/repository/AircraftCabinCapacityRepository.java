package com.airlinq.airlineservice.repository;

import com.airlinq.airlineservice.entity.AircraftCabinCapacity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AircraftCabinCapacityRepository extends JpaRepository<AircraftCabinCapacity, Long> {
}
