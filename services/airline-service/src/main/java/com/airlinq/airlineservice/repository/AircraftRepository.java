package com.airlinq.airlineservice.repository;

import com.airlinq.airlineservice.entity.Aircraft;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AircraftRepository extends JpaRepository<Aircraft, Long> {

    List<Aircraft> findByAirlineId(Long airlineId);

    List<Aircraft> findByAirlineIdAndActiveTrue(Long airlineId);

    Optional<Aircraft> findByIdAndAirlineId(Long id, Long airlineId);

    boolean existsByRegistrationNumber(String registrationNumber);

    boolean existsByRegistrationNumberAndIdNot(String registrationNumber, Long id);

    boolean existsByAirlineId(Long airlineId);
}
