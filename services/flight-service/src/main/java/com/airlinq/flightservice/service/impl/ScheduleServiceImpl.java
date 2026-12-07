package com.airlinq.flightservice.service.impl;

import com.airlinq.flightservice.client.AirlineClient;
import com.airlinq.flightservice.client.dto.AircraftResponse;
import com.airlinq.flightservice.client.dto.AirlineResponse;
import com.airlinq.flightservice.dto.request.CreateScheduleRequest;
import com.airlinq.flightservice.dto.request.UpdateScheduleRequest;
import com.airlinq.flightservice.dto.response.ScheduleResponse;
import com.airlinq.flightservice.entity.Flight;
import com.airlinq.flightservice.entity.FlightSchedule;
import com.airlinq.flightservice.enums.FlightStatus;
import com.airlinq.flightservice.enums.ScheduleStatus;
import com.airlinq.flightservice.exception.ResourceNotFoundException;
import com.airlinq.flightservice.repository.FlightInstanceRepository;
import com.airlinq.flightservice.repository.FlightRepository;
import com.airlinq.flightservice.repository.FlightScheduleRepository;
import com.airlinq.flightservice.service.ScheduleService;
import com.airlinq.flightservice.util.CurrentUser;
import jakarta.transaction.Transactional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

@Service
public class ScheduleServiceImpl implements ScheduleService {
    private final FlightRepository flightRepository;
    private final FlightScheduleRepository scheduleRepository;
    private final FlightInstanceRepository instanceRepository;
    private final AirlineClient airlineClient;
    private final CurrentUser currentUser;

    public ScheduleServiceImpl(FlightRepository flightRepository, FlightScheduleRepository scheduleRepository,
                               FlightInstanceRepository instanceRepository, AirlineClient airlineClient, CurrentUser currentUser) {
        this.flightRepository = flightRepository;
        this.scheduleRepository = scheduleRepository;
        this.instanceRepository = instanceRepository;
        this.airlineClient = airlineClient;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public ScheduleResponse create(CreateScheduleRequest request) {
        AirlineResponse airline = ownerAirline();
        Flight flight = ownedFlight(request.getFlightId(), airline.getId());
        validateFlightAndDates(flight, request.getValidFrom(), request.getValidTo());
        Long aircraftId = request.getAircraftId() == null ? flight.getDefaultAircraftId() : request.getAircraftId();
        validateAircraft(aircraftId, airline.getId());

        FlightSchedule schedule = new FlightSchedule();
        schedule.setFlight(flight);
        schedule.setAircraftId(aircraftId);
        schedule.setDepartureTime(request.getDepartureTime());
        schedule.setArrivalTime(request.getArrivalTime());
        schedule.setArrivalDayOffset(request.getArrivalDayOffset());
        schedule.setOperatingDays(request.getOperatingDays());
        schedule.setValidFrom(request.getValidFrom());
        schedule.setValidTo(request.getValidTo());
        return toResponse(scheduleRepository.save(schedule));
    }

    @Override
    public ScheduleResponse getById(Long id) {
        return toResponse(scheduleRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("SCHEDULE_NOT_FOUND")));
    }

    @Override
    public List<ScheduleResponse> getOwnSchedules() {
        AirlineResponse airline = ownerAirline();
        return scheduleRepository.findByFlight_AirlineIdAndStatus(airline.getId(), ScheduleStatus.ACTIVE)
                .stream().map(this::toResponse).toList();
    }

    @Override
    @Transactional
    public ScheduleResponse update(Long id, UpdateScheduleRequest request) {
        AirlineResponse airline = ownerAirline();
        FlightSchedule schedule = ownedSchedule(id, airline.getId());
        if (instanceRepository.existsByScheduleId(id)) throw new IllegalStateException("SCHEDULE_HAS_INSTANCES");
        validateFlightAndDates(schedule.getFlight(), request.getValidFrom(), request.getValidTo());
        Long aircraftId = request.getAircraftId() == null ? schedule.getFlight().getDefaultAircraftId() : request.getAircraftId();
        validateAircraft(aircraftId, airline.getId());
        schedule.setAircraftId(aircraftId);
        schedule.setDepartureTime(request.getDepartureTime());
        schedule.setArrivalTime(request.getArrivalTime());
        schedule.setArrivalDayOffset(request.getArrivalDayOffset());
        schedule.setOperatingDays(request.getOperatingDays());
        schedule.setValidFrom(request.getValidFrom());
        schedule.setValidTo(request.getValidTo());
        return toResponse(scheduleRepository.save(schedule));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        AirlineResponse airline = ownerAirline();
        FlightSchedule schedule = ownedSchedule(id, airline.getId());
        if (instanceRepository.existsByScheduleId(id)) throw new IllegalStateException("SCHEDULE_HAS_INSTANCES");
        schedule.setStatus(ScheduleStatus.INACTIVE);
        scheduleRepository.save(schedule);
    }

    private AirlineResponse ownerAirline() {
        currentUser.requireId();
        AirlineResponse airline = airlineClient.getOwnAirline();
        if (airline == null || airline.getId() == null) throw new ResourceNotFoundException("AIRLINE_NOT_FOUND");
        if (!"APPROVED".equalsIgnoreCase(airline.getStatus())) throw new IllegalStateException("AIRLINE_NOT_APPROVED");
        return airline;
    }

    private Flight ownedFlight(Long id, Long airlineId) {
        return flightRepository.findByIdAndAirlineIdAndActiveTrue(id, airlineId)
                .orElseThrow(() -> new ResourceNotFoundException("FLIGHT_NOT_FOUND"));
    }

    private FlightSchedule ownedSchedule(Long id, Long airlineId) {
        return scheduleRepository.findById(id)
                .filter(schedule -> schedule.getFlight().getAirlineId().equals(airlineId) && schedule.getStatus() == ScheduleStatus.ACTIVE)
                .orElseThrow(() -> new ResourceNotFoundException("SCHEDULE_NOT_FOUND"));
    }

    private void validateAircraft(Long aircraftId, Long airlineId) {
        AircraftResponse aircraft = airlineClient.getAircraftById(aircraftId);
        Long actualAirlineId = aircraft.getAirlineId() != null ? aircraft.getAirlineId()
                : aircraft.getAirline() == null ? null : aircraft.getAirline().getId();
        if (actualAirlineId == null || !airlineId.equals(actualAirlineId)) throw new AccessDeniedException("AIRCRAFT_NOT_OWNED");
    }

    private void validateFlightAndDates(Flight flight, LocalDate from, LocalDate to) {
        if (flight.getStatus() != FlightStatus.ACTIVE) throw new IllegalStateException("FLIGHT_NOT_ACTIVE");
        if (to.isBefore(from)) throw new IllegalArgumentException("VALID_TO_MUST_BE_AFTER_VALID_FROM");
    }

    private ScheduleResponse toResponse(FlightSchedule schedule) {
        return ScheduleResponse.builder().id(schedule.getId()).flightId(schedule.getFlight().getId())
                .flightNumber(schedule.getFlight().getFlightNumber()).aircraftId(schedule.getAircraftId())
                .departureTime(schedule.getDepartureTime()).arrivalTime(schedule.getArrivalTime())
                .arrivalDayOffset(schedule.getArrivalDayOffset()).operatingDays(schedule.getOperatingDays())
                .validFrom(schedule.getValidFrom()).validTo(schedule.getValidTo()).status(schedule.getStatus())
                .createdAt(schedule.getCreatedAt()).updatedAt(schedule.getUpdatedAt()).build();
    }
}
