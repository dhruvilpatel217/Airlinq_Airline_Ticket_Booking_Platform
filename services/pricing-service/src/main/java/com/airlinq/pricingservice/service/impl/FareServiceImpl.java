package com.airlinq.pricingservice.service.impl;

import com.airlinq.pricingservice.client.AirlineClient;
import com.airlinq.pricingservice.client.FlightClient;
import com.airlinq.pricingservice.client.dto.AircraftResponse;
import com.airlinq.pricingservice.client.dto.AirlineResponse;
import com.airlinq.pricingservice.client.dto.FlightInstanceResponse;
import com.airlinq.pricingservice.dto.request.CreateFareRequest;
import com.airlinq.pricingservice.dto.request.UpdateFareRequest;
import com.airlinq.pricingservice.dto.response.FareResponse;
import com.airlinq.pricingservice.dto.response.LowestFareResponse;
import com.airlinq.pricingservice.dto.response.PageResponse;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareStatus;
import com.airlinq.pricingservice.exception.DuplicateResourceException;
import com.airlinq.pricingservice.exception.ResourceNotFoundException;
import com.airlinq.pricingservice.exception.StaleFareVersionException;
import com.airlinq.pricingservice.pricing.PriceBreakdown;
import com.airlinq.pricingservice.repository.FareRepository;
import com.airlinq.pricingservice.service.AirlineOwnership;
import com.airlinq.pricingservice.service.FarePricer;
import com.airlinq.pricingservice.service.FareService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Transaction rule used throughout: every Feign call happens BEFORE the transaction opens.
 * A DB transaction must never stay open while waiting on the network (it would hold row locks
 * and a pooled connection for up to the Feign timeout).
 */
@Service
public class FareServiceImpl implements FareService {
    static final int MAX_BULK_INSTANCES = 50;
    static final int MAX_PAGE_SIZE = 100;

    private final FareRepository fareRepository;
    private final AirlineOwnership ownership;
    private final AirlineClient airlineClient;
    private final FlightClient flightClient;
    private final FarePricer farePricer;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public FareServiceImpl(FareRepository fareRepository, AirlineOwnership ownership, AirlineClient airlineClient,
                           FlightClient flightClient, FarePricer farePricer, TransactionTemplate transactionTemplate,
                           Clock clock) {
        this.fareRepository = fareRepository;
        this.ownership = ownership;
        this.airlineClient = airlineClient;
        this.flightClient = flightClient;
        this.farePricer = farePricer;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    @Override
    public FareResponse create(CreateFareRequest request) {
        // 1. Remote facts first (no transaction open).
        AirlineResponse airline = ownership.approvedOwnerAirline();
        FlightInstanceResponse instance = flightClient.getFlightInstanceById(request.getFlightInstanceId());
        if (!airline.getId().equals(instance.getAirlineId())) {
            throw new AccessDeniedException("FLIGHT_INSTANCE_NOT_OWNED");
        }
        Instant now = clock.instant();
        if (!instance.isSellable()) throw new IllegalStateException("FLIGHT_INSTANCE_NOT_SELLABLE");
        if (!instance.getDepartureUtc().isAfter(now)) throw new IllegalStateException("FLIGHT_ALREADY_DEPARTED");
        requireCabinOnAircraft(instance.getAircraftId(), request.getCabinClass());
        validateSaleWindow(request.getSaleStart(), request.getSaleEnd(), instance.getDepartureUtc());

        // 2. Local write. The pre-check gives a friendly error in the common case; the unique
        //    constraint is what actually guarantees no duplicates when two requests race.
        if (fareRepository.existsByFlightInstanceIdAndCabinClassAndFareType(
                instance.getId(), request.getCabinClass(), request.getFareType())) {
            throw new DuplicateResourceException("FARE_ALREADY_EXISTS");
        }
        Fare fare = new Fare();
        fare.setAirlineId(airline.getId());
        fare.setFlightInstanceId(instance.getId());
        fare.setFlightNumber(instance.getFlightNumber());
        fare.setDepartureUtc(instance.getDepartureUtc());
        fare.setCabinClass(request.getCabinClass());
        fare.setFareType(request.getFareType());
        fare.setBaseFare(request.getBaseFare());
        fare.setRefundable(request.isRefundable());
        fare.setChangeable(request.isChangeable());
        fare.setSaleStart(request.getSaleStart());
        fare.setSaleEnd(request.getSaleEnd());
        try {
            return toResponse(fareRepository.saveAndFlush(fare), now);
        } catch (DataIntegrityViolationException race) {
            throw new DuplicateResourceException("FARE_ALREADY_EXISTS");
        }
    }

    @Override
    public FareResponse update(Long id, UpdateFareRequest request) {
        AirlineResponse airline = ownership.ownerAirline();
        Fare saved = transactionTemplate.execute(status -> {
            Fare fare = ownership.ownedFare(id, airline.getId());
            // Check 1 (application level): the client edited the version it read.
            if (!fare.getVersion().equals(request.getVersion())) throw new StaleFareVersionException();
            validateSaleWindow(request.getSaleStart(), request.getSaleEnd(), fare.getDepartureUtc());
            fare.setBaseFare(request.getBaseFare());
            fare.setRefundable(request.isRefundable());
            fare.setChangeable(request.isChangeable());
            fare.setSaleStart(request.getSaleStart());
            fare.setSaleEnd(request.getSaleEnd());
            fare.setStatus(request.getStatus());
            // Check 2 (database level): "UPDATE ... WHERE id = ? AND version = ?". If another
            // transaction committed between our read and this flush, 0 rows match and Hibernate
            // throws ObjectOptimisticLockingFailureException -> 409.
            return fareRepository.saveAndFlush(fare);
        });
        return toResponse(saved, clock.instant());
    }

    @Override
    public void deactivate(Long id) {
        AirlineResponse airline = ownership.ownerAirline();
        transactionTemplate.executeWithoutResult(status -> {
            Fare fare = ownership.ownedFare(id, airline.getId());
            if (fare.getStatus() != FareStatus.INACTIVE) {
                fare.setStatus(FareStatus.INACTIVE);
                fareRepository.save(fare);
            }
        });
    }

    @Override
    public FareResponse getById(Long id) {
        Fare fare = fareRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("FARE_NOT_FOUND"));
        return toResponse(fare, clock.instant());
    }

    @Override
    public List<FareResponse> getBookableFares(Long flightInstanceId, CabinClass cabinClass) {
        Instant now = clock.instant();
        return fareRepository.findByFlightInstanceIdAndStatus(flightInstanceId, FareStatus.ACTIVE).stream()
                .filter(fare -> cabinClass == null || fare.getCabinClass() == cabinClass)
                .filter(fare -> fare.isBookableAt(now))
                .map(fare -> toResponse(fare, now))
                .sorted(Comparator.comparing(response -> response.getCurrentPrice().total()))
                .toList();
    }

    /**
     * Powers the search results page: one call and one SQL query for up to 50 flight instances,
     * instead of the client making one call per result (N+1 over HTTP).
     */
    @Override
    public List<LowestFareResponse> getLowestFares(List<Long> flightInstanceIds, CabinClass cabinClass) {
        List<Long> ids = List.copyOf(new LinkedHashSet<>(flightInstanceIds));
        if (ids.isEmpty() || ids.size() > MAX_BULK_INSTANCES) {
            throw new IllegalArgumentException("FLIGHT_INSTANCE_IDS_MUST_BE_1_TO_" + MAX_BULK_INSTANCES);
        }
        Instant now = clock.instant();
        Map<Long, Optional<LowestFareResponse>> cheapest = fareRepository
                .findByFlightInstanceIdInAndStatus(ids, FareStatus.ACTIVE).stream()
                .filter(fare -> cabinClass == null || fare.getCabinClass() == cabinClass)
                .filter(fare -> fare.isBookableAt(now))
                .map(fare -> toLowest(fare, farePricer.price(fare, fare.getDepartureUtc(), now)))
                .collect(Collectors.groupingBy(LowestFareResponse::getFlightInstanceId,
                        Collectors.minBy(Comparator.comparing(LowestFareResponse::getPricePerPassenger))));
        return ids.stream().map(cheapest::get).filter(Objects::nonNull).flatMap(Optional::stream).toList();
    }

    @Override
    public PageResponse<FareResponse> getOwnFares(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) throw new IllegalArgumentException("INVALID_PAGE_REQUEST");
        AirlineResponse airline = ownership.ownerAirline();
        Instant now = clock.instant();
        Page<Fare> fares = fareRepository.findByAirlineId(airline.getId(),
                PageRequest.of(page, size, Sort.by("departureUtc", "id")));
        return PageResponse.<FareResponse>builder()
                .content(fares.map(fare -> toResponse(fare, now)).getContent())
                .page(fares.getNumber()).size(fares.getSize()).totalElements(fares.getTotalElements())
                .totalPages(fares.getTotalPages()).last(fares.isLast()).build();
    }

    private void requireCabinOnAircraft(Long aircraftId, CabinClass cabinClass) {
        AircraftResponse aircraft = airlineClient.getAircraftById(aircraftId);
        boolean hasCabin = aircraft.getCapacities() != null && aircraft.getCapacities().stream()
                .anyMatch(capacity -> cabinClass.name().equalsIgnoreCase(capacity.getCabinClass())
                        && capacity.getSeatCount() != null && capacity.getSeatCount() > 0);
        if (!hasCabin) throw new IllegalArgumentException("CABIN_CLASS_NOT_ON_AIRCRAFT");
    }

    private static void validateSaleWindow(Instant saleStart, Instant saleEnd, Instant departureUtc) {
        if (saleStart != null && saleEnd != null && !saleStart.isBefore(saleEnd)) {
            throw new IllegalArgumentException("INVALID_SALE_WINDOW");
        }
        if (saleEnd != null && saleEnd.isAfter(departureUtc)) {
            throw new IllegalArgumentException("SALE_END_AFTER_DEPARTURE");
        }
    }

    private FareResponse toResponse(Fare fare, Instant now) {
        boolean bookable = fare.isBookableAt(now);
        PriceBreakdown price = bookable ? farePricer.price(fare, fare.getDepartureUtc(), now) : null;
        return FareResponse.builder()
                .id(fare.getId()).airlineId(fare.getAirlineId()).flightInstanceId(fare.getFlightInstanceId())
                .flightNumber(fare.getFlightNumber()).departureUtc(fare.getDepartureUtc())
                .cabinClass(fare.getCabinClass()).fareType(fare.getFareType()).baseFare(fare.getBaseFare())
                .currency(fare.getCurrency()).refundable(fare.isRefundable()).changeable(fare.isChangeable())
                .saleStart(fare.getSaleStart()).saleEnd(fare.getSaleEnd()).status(fare.getStatus())
                .bookable(bookable).version(fare.getVersion()).currentPrice(price)
                .createdAt(fare.getCreatedAt()).updatedAt(fare.getUpdatedAt()).build();
    }

    private static LowestFareResponse toLowest(Fare fare, PriceBreakdown price) {
        return LowestFareResponse.builder()
                .flightInstanceId(fare.getFlightInstanceId()).fareId(fare.getId())
                .cabinClass(fare.getCabinClass()).fareType(fare.getFareType())
                .pricePerPassenger(price.total()).currency(fare.getCurrency()).build();
    }
}
