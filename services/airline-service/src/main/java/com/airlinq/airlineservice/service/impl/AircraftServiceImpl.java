package com.airlinq.airlineservice.service.impl;

import com.airlinq.airlineservice.dto.request.CreateAircraftRequest;
import com.airlinq.airlineservice.dto.request.UpdateAircraftRequest;
import com.airlinq.airlineservice.dto.response.AircraftCapacityResponse;
import com.airlinq.airlineservice.dto.response.AircraftResponse;
import com.airlinq.airlineservice.dto.response.AirlineSummaryResponse;
import com.airlinq.airlineservice.entity.Aircraft;
import com.airlinq.airlineservice.entity.AircraftCabinCapacity;
import com.airlinq.airlineservice.entity.Airline;
import com.airlinq.airlineservice.enums.AircraftStatus;
import com.airlinq.airlineservice.enums.AirlineStatus;
import com.airlinq.airlineservice.exception.DuplicateResourceException;
import com.airlinq.airlineservice.exception.ResourceNotFoundException;
import com.airlinq.airlineservice.repository.AircraftRepository;
import com.airlinq.airlineservice.repository.AirlineRepository;
import com.airlinq.airlineservice.service.AircraftService;
import com.airlinq.airlineservice.util.CurrentUser;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class AircraftServiceImpl implements AircraftService {

    private final AircraftRepository aircraftRepository;
    private final AirlineRepository airlineRepository;
    private final CurrentUser currentUser;

    public AircraftServiceImpl(AircraftRepository aircraftRepository, AirlineRepository airlineRepository, CurrentUser currentUser) {
        this.aircraftRepository = aircraftRepository;
        this.airlineRepository = airlineRepository;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public AircraftResponse create(CreateAircraftRequest request) {
        Long ownerId = currentUser.id();
        Airline airline = airlineRepository.findByOwnerId(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));

        if (airline.getStatus() != AirlineStatus.APPROVED) {
            throw new IllegalStateException("AIRLINE_NOT_APPROVED");
        }

        if (aircraftRepository.existsByRegistrationNumber(request.getRegistrationNumber().toUpperCase())) {
            throw new DuplicateResourceException("REGISTRATION_NUMBER_EXISTS");
        }

        validateCapacities(request.getCapacities());

        Aircraft aircraft = new Aircraft();
        aircraft.setAirline(airline);
        aircraft.setRegistrationNumber(request.getRegistrationNumber().toUpperCase());
        aircraft.setManufacturer(request.getManufacturer());
        aircraft.setModel(request.getModel());
        aircraft.setStatus(request.getStatus() != null ? request.getStatus() : AircraftStatus.ACTIVE);
        aircraft.setActive(true);

        List<AircraftCabinCapacity> capacityList = new ArrayList<>();
        int totalSeats = 0;
        for (var item : request.getCapacities()) {
            AircraftCabinCapacity capacity = new AircraftCabinCapacity();
            capacity.setAircraft(aircraft);
            capacity.setCabinClass(item.getCabinClass());
            capacity.setSeatCount(item.getSeatCount());
            totalSeats += item.getSeatCount();
            capacityList.add(capacity);
        }

        aircraft.setTotalSeats(totalSeats);
        aircraft.setCabinCapacities(capacityList);
        Aircraft saved = aircraftRepository.save(aircraft);
        return toResponse(saved);
    }

    @Override
    public AircraftResponse getById(Long id) {
        Aircraft aircraft = aircraftRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("AIRCRAFT_NOT_FOUND"));
        return toResponse(aircraft);
    }

    @Override
    public List<AircraftResponse> getAllForOwner() {
        Long ownerId = currentUser.id();
        Airline airline = airlineRepository.findByOwnerId(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));

        return aircraftRepository.findByAirlineId(airline.getId()).stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public AircraftResponse update(Long id, UpdateAircraftRequest request) {
        Long ownerId = currentUser.id();
        Aircraft aircraft = aircraftRepository.findByIdAndAirlineId(id, airlineRepository.findByOwnerId(ownerId)
                .map(Airline::getId)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND")))
                .orElseThrow(() -> new ResourceNotFoundException("AIRCRAFT_NOT_FOUND"));

        validateCapacities(request.getCapacities());

        aircraft.setManufacturer(request.getManufacturer());
        aircraft.setModel(request.getModel());
        if (request.getStatus() != null) {
            aircraft.setStatus(request.getStatus());
        }

        aircraft.getCabinCapacities().clear();
        int totalSeats = 0;
        for (var item : request.getCapacities()) {
            AircraftCabinCapacity capacity = new AircraftCabinCapacity();
            capacity.setAircraft(aircraft);
            capacity.setCabinClass(item.getCabinClass());
            capacity.setSeatCount(item.getSeatCount());
            totalSeats += item.getSeatCount();
            aircraft.getCabinCapacities().add(capacity);
        }
        aircraft.setTotalSeats(totalSeats);

        return toResponse(aircraftRepository.save(aircraft));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        Long ownerId = currentUser.id();
        Aircraft aircraft = aircraftRepository.findByIdAndAirlineId(id, airlineRepository.findByOwnerId(ownerId)
                .map(Airline::getId)
                .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND")))
                .orElseThrow(() -> new ResourceNotFoundException("AIRCRAFT_NOT_FOUND"));

        aircraft.setActive(false);
        aircraftRepository.save(aircraft);
    }

    private void validateCapacities(List<com.airlinq.airlineservice.dto.request.AircraftCapacityItemRequest> capacities) {
        if (capacities == null || capacities.isEmpty()) {
            throw new IllegalArgumentException("At least one cabin capacity is required");
        }

        Set<String> seen = new HashSet<>();
        for (var capacity : capacities) {
            if (capacity.getCabinClass() == null) {
                throw new IllegalArgumentException("Cabin class is required");
            }
            String key = capacity.getCabinClass().name();
            if (!seen.add(key)) {
                throw new IllegalArgumentException("DUPLICATE_CABIN_CLASS");
            }
            if (capacity.getSeatCount() == null || capacity.getSeatCount() < 1) {
                throw new IllegalArgumentException("Seat count must be at least 1");
            }
        }
    }

    private AircraftResponse toResponse(Aircraft aircraft) {
        return AircraftResponse.builder()
                .id(aircraft.getId())
                .registrationNumber(aircraft.getRegistrationNumber())
                .manufacturer(aircraft.getManufacturer())
                .model(aircraft.getModel())
                .totalSeats(aircraft.getTotalSeats())
                .status(aircraft.getStatus())
                .active(aircraft.isActive())
                .airline(aircraft.getAirline() == null ? null : AirlineSummaryResponse.builder()
                        .id(aircraft.getAirline().getId())
                        .name(aircraft.getAirline().getName())
                        .code(aircraft.getAirline().getCode())
                        .logoUrl(aircraft.getAirline().getLogoUrl())
                        .status(aircraft.getAirline().getStatus())
                        .createdAt(aircraft.getAirline().getCreatedAt())
                        .build())
                .capacities(aircraft.getCabinCapacities() == null ? List.of() : aircraft.getCabinCapacities().stream()
                        .map(capacity -> AircraftCapacityResponse.builder()
                                .cabinClass(capacity.getCabinClass())
                                .seatCount(capacity.getSeatCount())
                                .build())
                        .toList())
                .createdAt(aircraft.getCreatedAt())
                .updatedAt(aircraft.getUpdatedAt())
                .build();
    }
}
