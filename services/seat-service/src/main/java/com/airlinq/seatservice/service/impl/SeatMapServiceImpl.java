package com.airlinq.seatservice.service.impl;

import com.airlinq.seatservice.client.AirlineClient;
import com.airlinq.seatservice.client.dto.AircraftResponse;
import com.airlinq.seatservice.client.dto.AirlineResponse;
import com.airlinq.seatservice.dto.request.CreateSeatMapRequest;
import com.airlinq.seatservice.dto.response.SeatMapResponse;
import com.airlinq.seatservice.entity.Seat;
import com.airlinq.seatservice.entity.SeatMap;
import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.exception.DuplicateResourceException;
import com.airlinq.seatservice.exception.ResourceNotFoundException;
import com.airlinq.seatservice.exception.SeatCountMismatchException;
import com.airlinq.seatservice.layout.CabinSection;
import com.airlinq.seatservice.layout.GeneratedSeat;
import com.airlinq.seatservice.layout.SeatLayoutGenerator;
import com.airlinq.seatservice.repository.SeatInstanceRepository;
import com.airlinq.seatservice.repository.SeatMapRepository;
import com.airlinq.seatservice.service.AirlineOwnership;
import com.airlinq.seatservice.service.SeatMapService;
import com.airlinq.seatservice.service.SeatMappers;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class SeatMapServiceImpl implements SeatMapService {
    private final SeatMapRepository seatMapRepository;
    private final SeatInstanceRepository seatInstanceRepository;
    private final AirlineOwnership ownership;
    private final AirlineClient airlineClient;
    private final SeatLayoutGenerator generator;
    private final TransactionTemplate transactionTemplate;

    public SeatMapServiceImpl(SeatMapRepository seatMapRepository, SeatInstanceRepository seatInstanceRepository,
                              AirlineOwnership ownership, AirlineClient airlineClient, SeatLayoutGenerator generator,
                              TransactionTemplate transactionTemplate) {
        this.seatMapRepository = seatMapRepository;
        this.seatInstanceRepository = seatInstanceRepository;
        this.ownership = ownership;
        this.airlineClient = airlineClient;
        this.generator = generator;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public SeatMapResponse create(CreateSeatMapRequest request) {
        // Remote facts first, outside any transaction.
        AirlineResponse airline = ownership.ownerAirline();
        AircraftResponse aircraft = airlineClient.getAircraftById(request.getAircraftId());
        if (aircraft.getAirline() == null || !airline.getId().equals(aircraft.getAirline().getId())) {
            throw new AccessDeniedException("AIRCRAFT_NOT_OWNED");
        }

        List<GeneratedSeat> seats = generator.generate(request.getSections().stream()
                .map(section -> new CabinSection(section.getCabinClass(), section.getFirstRow(), section.getLastRow(),
                        section.getLayout(), section.getExtraLegroomRows()))
                .toList());
        requireMatchesCapacity(seats, aircraft);

        if (seatMapRepository.existsByAircraftId(aircraft.getId())) throw new DuplicateResourceException("SEAT_MAP_ALREADY_EXISTS");

        SeatMap map = new SeatMap();
        map.setAirlineId(airline.getId());
        map.setAircraftId(aircraft.getId());
        map.setName(request.getName().trim());
        map.setTotalSeats(seats.size());
        for (GeneratedSeat generated : seats) {
            Seat seat = new Seat();
            seat.setSeatNumber(generated.seatNumber());
            seat.setRowNumber(generated.rowNumber());
            seat.setColumnLetter(generated.columnLetter());
            seat.setCabinClass(generated.cabinClass());
            seat.setSeatType(generated.seatType());
            seat.setExtraLegroom(generated.extraLegroom());
            map.addSeat(seat);
        }
        try {
            return SeatMappers.toResponse(seatMapRepository.saveAndFlush(map));
        } catch (DataIntegrityViolationException race) {
            throw new DuplicateResourceException("SEAT_MAP_ALREADY_EXISTS");
        }
    }

    @Override
    public SeatMapResponse getById(Long id) {
        return seatMapRepository.findWithSeatsById(id).map(SeatMappers::toResponse)
                .orElseThrow(() -> new ResourceNotFoundException("SEAT_MAP_NOT_FOUND"));
    }

    @Override
    public SeatMapResponse getByAircraftId(Long aircraftId) {
        return seatMapRepository.findWithSeatsByAircraftId(aircraftId).map(SeatMappers::toResponse)
                .orElseThrow(() -> new ResourceNotFoundException("SEAT_MAP_NOT_FOUND"));
    }

    /** Only while unused: once seat instances exist, bookings may reference these seats. */
    @Override
    public void delete(Long id) {
        AirlineResponse airline = ownership.ownerAirline();
        transactionTemplate.executeWithoutResult(status -> {
            SeatMap map = seatMapRepository.findByIdAndAirlineId(id, airline.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("SEAT_MAP_NOT_FOUND"));
            if (seatInstanceRepository.existsBySeatMapId(map.getId())) throw new IllegalStateException("SEAT_MAP_IN_USE");
            seatMapRepository.delete(map);
        });
    }

    /** The layout must produce exactly the seats airline-service says the aircraft has, per cabin. */
    private static void requireMatchesCapacity(List<GeneratedSeat> seats, AircraftResponse aircraft) {
        Map<CabinClass, Long> layout = seats.stream().collect(Collectors.groupingBy(
                GeneratedSeat::cabinClass, () -> new EnumMap<>(CabinClass.class), Collectors.counting()));
        Map<CabinClass, Long> expected = new EnumMap<>(CabinClass.class);
        if (aircraft.getCapacities() != null) {
            aircraft.getCapacities().stream()
                    .filter(capacity -> capacity.getSeatCount() != null && capacity.getSeatCount() > 0)
                    .forEach(capacity -> expected.put(CabinClass.valueOf(capacity.getCabinClass().toUpperCase()),
                            capacity.getSeatCount().longValue()));
        }
        Map<String, String> mismatches = new LinkedHashMap<>();
        for (CabinClass cabin : CabinClass.values()) {
            long want = expected.getOrDefault(cabin, 0L);
            long have = layout.getOrDefault(cabin, 0L);
            if (want != have) mismatches.put(cabin.name(), "expected " + want + ", layout has " + have);
        }
        if (!mismatches.isEmpty()) throw new SeatCountMismatchException(mismatches);
    }
}
