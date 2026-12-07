package com.airlinq.airlineservice.repository;

import com.airlinq.airlineservice.entity.Airline;
import com.airlinq.airlineservice.enums.AirlineStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AirlineRepository extends JpaRepository<Airline, Long> {

    Optional<Airline> findByOwnerId(Long ownerId);

    boolean existsByOwnerId(Long ownerId);

    Optional<Airline> findByCode(String code);

    boolean existsByCode(String code);

    boolean existsByCodeAndIdNot(String code, Long id);

    List<Airline> findByStatus(AirlineStatus status);

    Page<Airline> findAll(Pageable pageable);
}
