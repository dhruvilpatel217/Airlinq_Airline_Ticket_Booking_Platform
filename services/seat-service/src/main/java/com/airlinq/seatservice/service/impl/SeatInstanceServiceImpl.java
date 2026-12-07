package com.airlinq.seatservice.service.impl;

import com.airlinq.seatservice.client.FlightClient;
import com.airlinq.seatservice.client.dto.AirlineResponse;
import com.airlinq.seatservice.client.dto.FlightInstanceResponse;
import com.airlinq.seatservice.dto.request.GenerateSeatInstancesRequest;
import com.airlinq.seatservice.dto.response.AvailabilityResponse;
import com.airlinq.seatservice.dto.response.GenerationResponse;
import com.airlinq.seatservice.dto.response.SeatInstanceResponse;
import com.airlinq.seatservice.entity.Seat;
import com.airlinq.seatservice.entity.SeatInstance;
import com.airlinq.seatservice.entity.SeatMap;
import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.exception.ResourceNotFoundException;
import com.airlinq.seatservice.repository.SeatInstanceRepository;
import com.airlinq.seatservice.repository.SeatMapRepository;
import com.airlinq.seatservice.service.AirlineOwnership;
import com.airlinq.seatservice.service.SeatInstanceService;
import com.airlinq.seatservice.service.SeatMappers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Service
public class SeatInstanceServiceImpl implements SeatInstanceService {
    private final SeatInstanceRepository seatInstanceRepository;
    private final SeatMapRepository seatMapRepository;
    private final AirlineOwnership ownership;
    private final FlightClient flightClient;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public SeatInstanceServiceImpl(SeatInstanceRepository seatInstanceRepository, SeatMapRepository seatMapRepository,
                                   AirlineOwnership ownership, FlightClient flightClient,
                                   TransactionTemplate transactionTemplate, Clock clock) {
        this.seatInstanceRepository = seatInstanceRepository;
        this.seatMapRepository = seatMapRepository;
        this.ownership = ownership;
        this.flightClient = flightClient;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    /**
     * Idempotent: a second call (or two concurrent calls) never creates duplicates. The count
     * check handles the normal re-run; the unique key (flight_instance_id, seat_id) handles the
     * race where two requests both see 0 and both insert.
     */
    @Override
    public GenerationResponse generate(GenerateSeatInstancesRequest request) {
        AirlineResponse airline = ownership.approvedOwnerAirline();
        FlightInstanceResponse instance = flightClient.getFlightInstanceById(request.getFlightInstanceId());
        if (!airline.getId().equals(instance.getAirlineId())) throw new AccessDeniedException("FLIGHT_INSTANCE_NOT_OWNED");
        if (!instance.isSellable()) throw new IllegalStateException("FLIGHT_INSTANCE_NOT_SELLABLE");
        if (!instance.getDepartureUtc().isAfter(clock.instant())) throw new IllegalStateException("FLIGHT_ALREADY_DEPARTED");

        SeatMap map = seatMapRepository.findWithSeatsByAircraftId(instance.getAircraftId())
                .filter(found -> found.getAirlineId().equals(airline.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("SEAT_MAP_NOT_FOUND"));

        long existing = seatInstanceRepository.countByFlightInstanceId(instance.getId());
        if (existing > 0) return new GenerationResponse(instance.getId(), map.getId(), existing, 0, true);

        try {
            int created = transactionTemplate.execute(status -> {
                List<SeatInstance> rows = new ArrayList<>(map.getSeats().size());
                for (Seat seat : map.getSeats()) rows.add(newInstance(instance, map, seat));
                seatInstanceRepository.saveAll(rows);
                seatInstanceRepository.flush();
                return rows.size();
            });
            return new GenerationResponse(instance.getId(), map.getId(), created, created, false);
        } catch (DataIntegrityViolationException race) {
            long total = seatInstanceRepository.countByFlightInstanceId(instance.getId());
            return new GenerationResponse(instance.getId(), map.getId(), total, 0, true);
        }
    }

    @Override
    public List<SeatInstanceResponse> getForFlightInstance(Long flightInstanceId, CabinClass cabinClass) {
        Instant now = clock.instant();
        return seatInstanceRepository.findByFlightInstanceIdOrderByRowNumberAscSeatNumberAsc(flightInstanceId).stream()
                .filter(seat -> cabinClass == null || seat.getCabinClass() == cabinClass)
                .map(seat -> SeatMappers.toResponse(seat, now))
                .toList();
    }

    @Override
    public AvailabilityResponse getAvailability(Long flightInstanceId) {
        Instant now = clock.instant();
        Map<CabinClass, long[]> counts = new EnumMap<>(CabinClass.class); // [total, available, held, booked, blocked]
        for (SeatInstance seat : seatInstanceRepository.findByFlightInstanceIdOrderByRowNumberAscSeatNumberAsc(flightInstanceId)) {
            long[] c = counts.computeIfAbsent(seat.getCabinClass(), cabin -> new long[5]);
            c[0]++;
            switch (seat.effectiveStatus(now)) {
                case AVAILABLE -> c[1]++;
                case HELD -> c[2]++;
                case BOOKED -> c[3]++;
                case BLOCKED -> c[4]++;
            }
        }
        if (counts.isEmpty()) throw new ResourceNotFoundException("SEAT_INSTANCES_NOT_GENERATED");
        List<AvailabilityResponse.CabinAvailability> cabins = counts.entrySet().stream().map(entry -> {
            long[] c = entry.getValue();
            long sellable = c[0] - c[4];
            double loadFactor = sellable == 0 ? 0.0 : Math.round((c[2] + c[3]) * 10000.0 / sellable) / 10000.0;
            return new AvailabilityResponse.CabinAvailability(entry.getKey(), c[0], c[1], c[2], c[3], c[4], loadFactor);
        }).toList();
        return new AvailabilityResponse(flightInstanceId, cabins);
    }

    @Override
    public SeatInstanceResponse getById(Long id) {
        return seatInstanceRepository.findById(id).map(seat -> SeatMappers.toResponse(seat, clock.instant()))
                .orElseThrow(() -> new ResourceNotFoundException("SEAT_INSTANCE_NOT_FOUND"));
    }

    @Override
    public SeatInstanceResponse block(Long id) {
        AirlineResponse airline = ownership.ownerAirline();
        Instant now = clock.instant();
        int updated = transactionTemplate.execute(status -> seatInstanceRepository.block(id, airline.getId(), now,
                LocalDateTime.now(clock), SeatStatus.AVAILABLE, SeatStatus.HELD, SeatStatus.BLOCKED));
        return afterOwnerTransition(id, airline.getId(), updated, "SEAT_NOT_AVAILABLE_TO_BLOCK");
    }

    @Override
    public SeatInstanceResponse unblock(Long id) {
        AirlineResponse airline = ownership.ownerAirline();
        int updated = transactionTemplate.execute(status -> seatInstanceRepository.unblock(id, airline.getId(),
                LocalDateTime.now(clock), SeatStatus.AVAILABLE, SeatStatus.BLOCKED));
        return afterOwnerTransition(id, airline.getId(), updated, "SEAT_NOT_BLOCKED");
    }

    /** 0 rows updated means either "not yours / not found" (404) or "wrong state" (409). */
    private SeatInstanceResponse afterOwnerTransition(Long id, Long airlineId, int updated, String conflictCode) {
        SeatInstance seat = seatInstanceRepository.findById(id)
                .filter(found -> found.getAirlineId().equals(airlineId))
                .orElseThrow(() -> new ResourceNotFoundException("SEAT_INSTANCE_NOT_FOUND"));
        if (updated == 0) throw new IllegalStateException(conflictCode);
        return SeatMappers.toResponse(seat, clock.instant());
    }

    private static SeatInstance newInstance(FlightInstanceResponse instance, SeatMap map, Seat seat) {
        SeatInstance row = new SeatInstance();
        row.setFlightInstanceId(instance.getId());
        row.setAirlineId(map.getAirlineId());
        row.setSeatMapId(map.getId());
        row.setSeatId(seat.getId());
        row.setSeatNumber(seat.getSeatNumber());
        row.setRowNumber(seat.getRowNumber());
        row.setCabinClass(seat.getCabinClass());
        row.setSeatType(seat.getSeatType());
        row.setExtraLegroom(seat.isExtraLegroom());
        return row;
    }
}
