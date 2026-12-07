package com.airlinq.flightservice.service.impl;

import com.airlinq.flightservice.client.AirlineClient;
import com.airlinq.flightservice.client.LocationClient;
import com.airlinq.flightservice.client.dto.AircraftResponse;
import com.airlinq.flightservice.client.dto.AirlineResponse;
import com.airlinq.flightservice.client.dto.AirportResponse;
import com.airlinq.flightservice.dto.request.CreateFlightRequest;
import com.airlinq.flightservice.dto.request.FlightStatusRequest;
import com.airlinq.flightservice.dto.request.UpdateFlightRequest;
import com.airlinq.flightservice.dto.response.*;
import com.airlinq.flightservice.entity.Flight;
import com.airlinq.flightservice.enums.FlightStatus;
import com.airlinq.flightservice.exception.DuplicateResourceException;
import com.airlinq.flightservice.exception.ResourceNotFoundException;
import com.airlinq.flightservice.repository.FlightRepository;
import com.airlinq.flightservice.repository.FlightScheduleRepository;
import com.airlinq.flightservice.service.FlightService;
import com.airlinq.flightservice.util.CurrentUser;
import jakarta.transaction.Transactional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class FlightServiceImpl implements FlightService {
    private final FlightRepository flightRepository;
    private final FlightScheduleRepository scheduleRepository;
    private final AirlineClient airlineClient;
    private final LocationClient locationClient;
    private final CurrentUser currentUser;

    public FlightServiceImpl(FlightRepository flightRepository, FlightScheduleRepository scheduleRepository,
                             AirlineClient airlineClient, LocationClient locationClient, CurrentUser currentUser) {
        this.flightRepository = flightRepository;
        this.scheduleRepository = scheduleRepository;
        this.airlineClient = airlineClient;
        this.locationClient = locationClient;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public FlightResponse create(CreateFlightRequest request) {
        validateRoute(request.getOriginAirportId(), request.getDestinationAirportId());
        AirlineResponse airline = approvedOwnerAirline();
        AircraftResponse aircraft = ownedAircraft(request.getDefaultAircraftId(), airline.getId());
        AirportResponse origin = activeAirport(request.getOriginAirportId(), "ORIGIN_AIRPORT_NOT_FOUND");
        AirportResponse destination = activeAirport(request.getDestinationAirportId(), "DESTINATION_AIRPORT_NOT_FOUND");

        String number = request.getFlightNumber().trim().toUpperCase();
        if (flightRepository.existsByAirlineIdAndFlightNumber(airline.getId(), number)) {
            throw new DuplicateResourceException("FLIGHT_NUMBER_EXISTS");
        }

        Flight flight = new Flight();
        flight.setAirlineId(airline.getId());
        flight.setFlightNumber(number);
        flight.setOriginAirportId(origin.getId());
        flight.setDestinationAirportId(destination.getId());
        flight.setDefaultAircraftId(aircraft.getId());
        return toResponse(flightRepository.save(flight), airline, origin, destination);
    }

    @Override
    public FlightResponse getById(Long id) {
        return toResponse(flightRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("FLIGHT_NOT_FOUND")), null, null, null);
    }

    @Override
    public List<FlightResponse> getOwnFlights() {
        AirlineResponse airline = ownerAirline();
        return flightRepository.findByAirlineIdAndActiveTrue(airline.getId()).stream()
                .map(flight -> toResponse(flight, airline, null, null)).toList();
    }

    @Override
    @Transactional
    public FlightResponse update(Long id, UpdateFlightRequest request) {
        AirlineResponse airline = ownerAirline();
        Flight flight = ownedFlight(id, airline.getId());
        AircraftResponse aircraft = ownedAircraft(request.getDefaultAircraftId(), airline.getId());
        flight.setDefaultAircraftId(aircraft.getId());
        return toResponse(flightRepository.save(flight), airline, null, null);
    }

    @Override
    @Transactional
    public FlightResponse changeStatus(Long id, FlightStatusRequest request) {
        AirlineResponse airline = currentUser.isAdmin() ? null : ownerAirline();
        Flight flight = currentUser.isAdmin()
            ? flightRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("FLIGHT_NOT_FOUND"))
            : ownedFlight(id, airline.getId());
        flight.setStatus(request.getStatus());
        return toResponse(flightRepository.save(flight), airline, null, null);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        AirlineResponse airline = ownerAirline();
        Flight flight = ownedFlight(id, airline.getId());
        if (scheduleRepository.existsByFlightId(id)) {
            throw new IllegalStateException("FLIGHT_HAS_SCHEDULES");
        }
        flight.setActive(false);
        flight.setStatus(FlightStatus.INACTIVE);
        flightRepository.save(flight);
    }

    private AirlineResponse approvedOwnerAirline() {
        AirlineResponse airline = ownerAirline();
        if (!"APPROVED".equalsIgnoreCase(airline.getStatus())) {
            throw new IllegalStateException("AIRLINE_NOT_APPROVED");
        }
        return airline;
    }

    private AirlineResponse ownerAirline() {
        currentUser.requireId();
        AirlineResponse airline = airlineClient.getOwnAirline();
        if (airline == null || airline.getId() == null) throw new ResourceNotFoundException("AIRLINE_NOT_FOUND");
        return airline;
    }

    private AircraftResponse ownedAircraft(Long aircraftId, Long airlineId) {
        AircraftResponse aircraft = airlineClient.getAircraftById(aircraftId);
        Long aircraftAirlineId = aircraft.getAirlineId() != null ? aircraft.getAirlineId()
                : aircraft.getAirline() == null ? null : aircraft.getAirline().getId();
        if (aircraftAirlineId == null || !airlineId.equals(aircraftAirlineId)) {
            throw new AccessDeniedException("AIRCRAFT_NOT_OWNED");
        }
        return aircraft;
    }

    private AirportResponse activeAirport(Long id, String notFoundCode) {
        AirportResponse airport = locationClient.getAirportById(id);
        if (airport == null || airport.getId() == null) throw new ResourceNotFoundException(notFoundCode);
        if (!airport.isActive()) throw new IllegalStateException("AIRPORT_NOT_ACTIVE");
        return airport;
    }

    private Flight ownedFlight(Long id, Long airlineId) {
        return flightRepository.findByIdAndAirlineIdAndActiveTrue(id, airlineId)
                .orElseThrow(() -> new ResourceNotFoundException("FLIGHT_NOT_FOUND"));
    }

    private void validateRoute(Long origin, Long destination) {
        if (origin.equals(destination)) throw new IllegalArgumentException("INVALID_ROUTE");
    }

    private FlightResponse toResponse(Flight flight, AirlineResponse airline, AirportResponse origin, AirportResponse destination) {
        return FlightResponse.builder()
                .id(flight.getId()).airlineId(flight.getAirlineId()).flightNumber(flight.getFlightNumber())
                .originAirportId(flight.getOriginAirportId()).destinationAirportId(flight.getDestinationAirportId())
                .defaultAircraftId(flight.getDefaultAircraftId()).status(flight.getStatus()).active(flight.isActive())
                .airline(airline == null ? null : AirlineSummaryResponse.builder().id(airline.getId()).name(airline.getName()).code(airline.getCode()).logoUrl(airline.getLogoUrl()).build())
                .origin(toAirportSummary(origin)).destination(toAirportSummary(destination))
                .createdAt(flight.getCreatedAt()).updatedAt(flight.getUpdatedAt()).build();
    }

    private AirportSummaryResponse toAirportSummary(AirportResponse airport) {
        if (airport == null) return null;
        return AirportSummaryResponse.builder().id(airport.getId()).iataCode(airport.getIataCode()).name(airport.getName())
                .timezone(airport.getTimezone()).city(airport.getCity() == null ? null : airport.getCity().getName()).build();
    }
}
