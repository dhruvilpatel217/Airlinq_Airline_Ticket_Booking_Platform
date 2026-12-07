package com.airlinq.flightservice.service.impl;

import com.airlinq.flightservice.client.AirlineClient;
import com.airlinq.flightservice.client.LocationClient;
import com.airlinq.flightservice.client.dto.AirportResponse;
import com.airlinq.flightservice.dto.request.GenerateInstancesRequest;
import com.airlinq.flightservice.dto.request.InstanceStatusRequest;
import com.airlinq.flightservice.dto.request.SearchFlightInstanceRequest;
import com.airlinq.flightservice.dto.response.*;
import com.airlinq.flightservice.entity.FlightInstance;
import com.airlinq.flightservice.entity.FlightSchedule;
import com.airlinq.flightservice.enums.FlightInstanceStatus;
import com.airlinq.flightservice.exception.InvalidScheduleException;
import com.airlinq.flightservice.exception.InvalidStateTransitionException;
import com.airlinq.flightservice.exception.ResourceNotFoundException;
import com.airlinq.flightservice.repository.FlightInstanceRepository;
import com.airlinq.flightservice.repository.FlightScheduleRepository;
import com.airlinq.flightservice.repository.specification.FlightInstanceSpecification;
import com.airlinq.flightservice.service.FlightInstanceService;
import com.airlinq.flightservice.util.CurrentUser;
import jakarta.transaction.Transactional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

@Service
public class FlightInstanceServiceImpl implements FlightInstanceService {
    private static final int MAX_GENERATION_DAYS = 400;
    private final FlightScheduleRepository scheduleRepository;
    private final FlightInstanceRepository instanceRepository;
    private final AirlineClient airlineClient;
    private final LocationClient locationClient;
    private final CurrentUser currentUser;

    public FlightInstanceServiceImpl(FlightScheduleRepository scheduleRepository, FlightInstanceRepository instanceRepository,
                                     AirlineClient airlineClient, LocationClient locationClient, CurrentUser currentUser) {
        this.scheduleRepository = scheduleRepository;
        this.instanceRepository = instanceRepository;
        this.airlineClient = airlineClient;
        this.locationClient = locationClient;
        this.currentUser = currentUser;
    }

    @Override
    @Transactional
    public GenerationResponse generate(GenerateInstancesRequest request) {
        FlightSchedule schedule = ownedSchedule(request.getScheduleId());
        LocalDate from = request.getFromDate();
        LocalDate to = request.getToDate();
        long rangeDays = Duration.between(from.atStartOfDay(), to.plusDays(1).atStartOfDay()).toDays();
        if (to.isBefore(from)) throw new IllegalArgumentException("INVALID_GENERATION_RANGE");
        if (rangeDays > MAX_GENERATION_DAYS) throw new IllegalArgumentException("GENERATION_RANGE_TOO_LARGE");
        if (from.isBefore(schedule.getValidFrom()) || to.isAfter(schedule.getValidTo())) throw new IllegalArgumentException("RANGE_OUTSIDE_SCHEDULE_VALIDITY");

        AirportResponse origin = airport(schedule.getFlight().getOriginAirportId());
        AirportResponse destination = airport(schedule.getFlight().getDestinationAirportId());
        List<LocalDate> candidates = new ArrayList<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            if (schedule.getOperatingDays().contains(date.getDayOfWeek())) candidates.add(date);
        }
        Set<LocalDate> existing = new HashSet<>(instanceRepository.findByScheduleIdAndFlightDateIn(schedule.getId(), candidates)
                .stream().map(FlightInstance::getFlightDate).toList());
        List<FlightInstance> newInstances = new ArrayList<>();
        for (LocalDate date : candidates) {
            if (existing.contains(date)) continue;
            Instant departure = ZonedDateTime.of(date, schedule.getDepartureTime(), ZoneId.of(origin.getTimezone())).toInstant();
            Instant arrival = ZonedDateTime.of(date.plusDays(schedule.getArrivalDayOffset()), schedule.getArrivalTime(), ZoneId.of(destination.getTimezone())).toInstant();
            long duration = Duration.between(departure, arrival).toMinutes();
            if (duration <= 0) throw new InvalidScheduleException("INVALID_SCHEDULE_TIMING");
            FlightInstance instance = new FlightInstance();
            instance.setSchedule(schedule);
            instance.setFlightNumber(schedule.getFlight().getFlightNumber());
            instance.setFlightDate(date);
            instance.setOriginAirportId(origin.getId());
            instance.setDestinationAirportId(destination.getId());
            instance.setOriginTimezone(origin.getTimezone());
            instance.setDestinationTimezone(destination.getTimezone());
            instance.setAirlineId(schedule.getFlight().getAirlineId());
            instance.setAircraftId(schedule.getAircraftId());
            instance.setDepartureUtc(departure);
            instance.setArrivalUtc(arrival);
            instance.setDurationMinutes((int) duration);
            instance.setStatus(FlightInstanceStatus.SCHEDULED);
            newInstances.add(instance);
        }
        instanceRepository.saveAll(newInstances);
        return GenerationResponse.builder().scheduleId(schedule.getId()).generated(newInstances.size())
                .skipped(existing.size()).rangeDays(rangeDays).build();
    }

    @Override
    @Transactional
    public FlightInstanceResponse getById(Long id) {
        return toResponse(instanceRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("INSTANCE_NOT_FOUND")));
    }

    @Override
    @Transactional
    public List<FlightInstanceResponse> getBulk(List<Long> ids) {
        if (ids == null || ids.size() > 100) throw new IllegalArgumentException("BULK_LIMIT_EXCEEDED");
        return instanceRepository.findAllById(ids).stream().map(this::toResponse).toList();
    }

    @Override
    @Transactional
    public PageResponse<FlightInstanceResponse> search(SearchFlightInstanceRequest request) {
        int size = Math.min(Math.max(request.getSize(), 1), 100);
        int page = Math.max(request.getPage(), 0);
        Specification<FlightInstance> specification = Specification.where(
                request.getStatus() == null ? FlightInstanceSpecification.notCancelled() : FlightInstanceSpecification.none())
            .and(FlightInstanceSpecification.origin(request.getOriginAirportId()))
                .and(FlightInstanceSpecification.destination(request.getDestinationAirportId()))
                .and(FlightInstanceSpecification.airline(request.getAirlineId()))
                .and(FlightInstanceSpecification.date(request.getDate()));
        if (request.getStatus() != null) specification = specification.and(FlightInstanceSpecification.status(request.getStatus()));
        Page<FlightInstance> result = instanceRepository.findAll(specification, PageRequest.of(page, size, Sort.by("departureUtc").ascending()));
        return PageResponse.<FlightInstanceResponse>builder().content(result.getContent().stream().map(this::toResponse).toList())
                .page(result.getNumber()).size(result.getSize()).totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages()).last(result.isLast()).build();
    }

    @Override
    @Transactional
    public FlightInstanceResponse changeStatus(Long id, InstanceStatusRequest request) {
        FlightInstance instance = ownedInstance(id);
        if (!instance.getStatus().canTransitionTo(request.getStatus())) throw new InvalidStateTransitionException("INVALID_STATUS_TRANSITION");
        instance.setStatus(request.getStatus());
        return toResponse(instanceRepository.save(instance));
    }

    @Override
    public FlightInstanceResponse update(Long id, InstanceStatusRequest request) {
        return changeStatus(id, request);
    }

    @Override
    @Transactional
    public void delete(Long id) {
        FlightInstance instance = ownedInstance(id);
        if (instance.getStatus() != FlightInstanceStatus.SCHEDULED || !instance.getDepartureUtc().isAfter(Instant.now())) {
            throw new IllegalStateException("INSTANCE_DELETE_BLOCKED");
        }
        instanceRepository.delete(instance);
    }

    private FlightSchedule ownedSchedule(Long id) {
        FlightSchedule schedule = scheduleRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("SCHEDULE_NOT_FOUND"));
        if (currentUser.isAdmin()) return schedule;
        var airline = airlineClient.getOwnAirline();
        if (airline == null || !airline.getId().equals(schedule.getFlight().getAirlineId())) {
            throw new AccessDeniedException("NOT_YOUR_SCHEDULE");
        }
        return schedule;
    }

    private FlightInstance ownedInstance(Long id) {
        FlightInstance instance = instanceRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("INSTANCE_NOT_FOUND"));
        if (currentUser.isAdmin()) return instance;
        var airline = airlineClient.getOwnAirline();
        if (airline == null || !airline.getId().equals(instance.getAirlineId())) {
            throw new AccessDeniedException("NOT_YOUR_INSTANCE");
        }
        return instance;
    }

    private AirportResponse airport(Long id) {
        AirportResponse airport = locationClient.getAirportById(id);
        if (airport == null || airport.getId() == null) throw new ResourceNotFoundException("AIRPORT_NOT_FOUND");
        if (!airport.isActive()) throw new IllegalStateException("AIRPORT_NOT_ACTIVE");
        return airport;
    }

    private FlightInstanceResponse toResponse(FlightInstance instance) {
        return FlightInstanceResponse.builder().id(instance.getId()).scheduleId(instance.getSchedule().getId())
                .flightNumber(instance.getFlightNumber()).flightDate(instance.getFlightDate()).airlineId(instance.getAirlineId())
                .aircraftId(instance.getAircraftId()).originAirportId(instance.getOriginAirportId()).destinationAirportId(instance.getDestinationAirportId())
                .origin(AirportSummaryResponse.builder().id(instance.getOriginAirportId()).timezone(instance.getOriginTimezone()).build())
                .destination(AirportSummaryResponse.builder().id(instance.getDestinationAirportId()).timezone(instance.getDestinationTimezone()).build())
                .departureUtc(instance.getDepartureUtc()).departureLocal(instance.getDepartureUtc().atZone(ZoneId.of(instance.getOriginTimezone())).toString())
                .arrivalUtc(instance.getArrivalUtc()).arrivalLocal(instance.getArrivalUtc().atZone(ZoneId.of(instance.getDestinationTimezone())).toString())
                .durationMinutes(instance.getDurationMinutes()).status(instance.getStatus()).build();
    }
}
