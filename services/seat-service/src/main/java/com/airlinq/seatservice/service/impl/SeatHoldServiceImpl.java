package com.airlinq.seatservice.service.impl;

import com.airlinq.seatservice.config.SeatProperties;
import com.airlinq.seatservice.dto.request.ConfirmSeatsRequest;
import com.airlinq.seatservice.dto.request.HoldSeatsRequest;
import com.airlinq.seatservice.dto.request.ReleaseSeatsRequest;
import com.airlinq.seatservice.dto.response.HoldResponse;
import com.airlinq.seatservice.dto.response.SeatInstanceResponse;
import com.airlinq.seatservice.dto.response.SeatOperationResponse;
import com.airlinq.seatservice.entity.SeatInstance;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.exception.HoldLostException;
import com.airlinq.seatservice.exception.SeatsUnavailableException;
import com.airlinq.seatservice.repository.SeatInstanceRepository;
import com.airlinq.seatservice.service.SeatHoldService;
import com.airlinq.seatservice.service.SeatMappers;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Concurrency design (the core of the platform):
 *
 * 1. Atomic per seat   - each seat is claimed by one conditional UPDATE (see SeatInstanceRepository).
 * 2. All-or-nothing    - all seats of a hold are claimed in ONE transaction; if any claim matches
 *                        0 rows we throw, and the rollback releases the seats already claimed.
 * 3. No deadlocks      - seats are always claimed in ascending id order. Two holds that overlap
 *                        lock their common seats in the same order, so a wait-for cycle
 *                        (A waits for B while B waits for A) cannot form.
 * 4. Lazy expiry       - an expired hold counts as free inside the UPDATE itself, so correctness
 *                        never depends on the background sweeper having run.
 * 5. Idempotency       - hold/confirm/release/cancel can be retried with the same holdRef safely.
 */
@Service
public class SeatHoldServiceImpl implements SeatHoldService {
    private final SeatInstanceRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final SeatProperties properties;
    private final Clock clock;

    public SeatHoldServiceImpl(SeatInstanceRepository repository, TransactionTemplate transactionTemplate,
                               SeatProperties properties, Clock clock) {
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public HoldResponse hold(HoldSeatsRequest request) {
        List<Long> ids = sortedDistinct(request.getSeatInstanceIds());
        if (ids.size() > properties.maxSeatsPerHold()) throw new IllegalArgumentException("TOO_MANY_SEATS");

        Instant now = clock.instant();
        Instant heldUntil = now.plus(properties.holdTtl());
        try {
            transactionTemplate.executeWithoutResult(status -> {
                for (Long id : ids) { // ascending order = global lock order
                    int claimed = repository.tryHold(id, request.getFlightInstanceId(), request.getHoldRef(),
                            request.getUserId(), heldUntil, now, LocalDateTime.now(clock),
                            SeatStatus.HELD, SeatStatus.AVAILABLE);
                    if (claimed == 0) throw new SeatsUnavailableException(Map.of()); // -> rollback
                }
            });
        } catch (SeatsUnavailableException | PessimisticLockingFailureException lost) {
            // Transaction rolled back: nothing is held. Tell the caller which seats are taken.
            throw new SeatsUnavailableException(describeUnavailable(ids, request, now));
        }

        List<SeatInstanceResponse> seats = repository.findAllById(ids).stream()
                .sorted(Comparator.comparing(SeatInstance::getId))
                .map(seat -> SeatMappers.toResponse(seat, now))
                .toList();
        return new HoldResponse(request.getHoldRef(), request.getFlightInstanceId(), seats, heldUntil);
    }

    /**
     * Update first, then count. Counting AFTER the update makes a duplicate/concurrent confirm
     * with the same holdRef succeed (seats already BOOKED by us count), instead of failing.
     */
    @Override
    public SeatOperationResponse confirm(ConfirmSeatsRequest request) {
        List<Long> ids = sortedDistinct(request.getSeatInstanceIds());
        int confirmed = transactionTemplate.execute(status -> {
            int updated = repository.confirm(ids, request.getHoldRef(), LocalDateTime.now(clock),
                    SeatStatus.HELD, SeatStatus.BOOKED);
            long bookedByUs = repository.countByIdInAndHoldRefAndStatus(ids, request.getHoldRef(), SeatStatus.BOOKED);
            if (bookedByUs != ids.size()) throw new HoldLostException(); // -> rollback, nothing confirmed
            return updated;
        });
        return new SeatOperationResponse(request.getHoldRef(), "CONFIRM", confirmed);
    }

    @Override
    public SeatOperationResponse release(ReleaseSeatsRequest request) {
        int freed = transactionTemplate.execute(status -> repository.freeByHoldRef(request.getHoldRef(),
                SeatStatus.HELD, LocalDateTime.now(clock), SeatStatus.AVAILABLE));
        return new SeatOperationResponse(request.getHoldRef(), "RELEASE", freed);
    }

    @Override
    public SeatOperationResponse cancel(ReleaseSeatsRequest request) {
        int freed = transactionTemplate.execute(status -> repository.freeByHoldRef(request.getHoldRef(),
                SeatStatus.BOOKED, LocalDateTime.now(clock), SeatStatus.AVAILABLE));
        return new SeatOperationResponse(request.getHoldRef(), "CANCEL", freed);
    }

    /** Read after the rollback, for the error body only (may already be slightly stale, that is fine). */
    private Map<String, String> describeUnavailable(List<Long> ids, HoldSeatsRequest request, Instant now) {
        Map<Long, SeatInstance> found = repository.findAllById(ids).stream()
                .collect(Collectors.toMap(SeatInstance::getId, Function.identity()));
        Map<String, String> unavailable = new LinkedHashMap<>();
        for (Long id : ids) {
            SeatInstance seat = found.get(id);
            if (seat == null || !seat.getFlightInstanceId().equals(request.getFlightInstanceId())) {
                unavailable.put(String.valueOf(id), "NOT_FOUND");
                continue;
            }
            SeatStatus status = seat.effectiveStatus(now);
            boolean ours = status == SeatStatus.HELD && request.getHoldRef().equals(seat.getHoldRef());
            if (status != SeatStatus.AVAILABLE && !ours) unavailable.put(String.valueOf(id), seat.getSeatNumber() + ":" + status);
        }
        if (unavailable.isEmpty()) unavailable.put("retry", "Seats changed while holding. Retry the request.");
        return unavailable;
    }

    private static List<Long> sortedDistinct(List<Long> ids) {
        return ids.stream().distinct().sorted().toList();
    }
}
