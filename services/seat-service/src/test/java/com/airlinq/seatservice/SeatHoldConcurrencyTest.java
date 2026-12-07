package com.airlinq.seatservice;

import com.airlinq.seatservice.dto.request.ConfirmSeatsRequest;
import com.airlinq.seatservice.dto.request.HoldSeatsRequest;
import com.airlinq.seatservice.entity.SeatInstance;
import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.enums.SeatType;
import com.airlinq.seatservice.exception.SeatsUnavailableException;
import com.airlinq.seatservice.repository.SeatInstanceRepository;
import com.airlinq.seatservice.service.SeatHoldService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Proves the hold protocol against a REAL MySQL/InnoDB (row locks, isolation, deadlock
 * detection), which no mock can do. Uses a throwaway database that is created and dropped.
 *
 * Runs only when DB_PASSWORD is set, so a machine without MySQL simply skips it.
 */
@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "seat.sweeper.enabled=false",
        "spring.datasource.url=jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/airlinq_seat_test_db?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=30",
        "logging.level.org.hibernate.SQL=off"
})
class SeatHoldConcurrencyTest {
    private static final AtomicLong FLIGHT_IDS = new AtomicLong(System.nanoTime() % 1_000_000);

    @Autowired SeatHoldService holdService;
    @Autowired SeatInstanceRepository repository;
    @Autowired JdbcTemplate jdbc;

    @Test
    void hundredUsersRaceForOneSeatExactlyOneWins() throws Exception {
        long flight = FLIGHT_IDS.incrementAndGet();
        SeatInstance seat = seed(flight, 1).get(0);

        int threads = 100;
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger losers = new AtomicInteger();
        List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());
        Map<Integer, String> winnerRefs = new ConcurrentHashMap<>();

        race(threads, i -> {
            try {
                holdService.hold(hold(flight, List.of(seat.getId()), "REF-" + flight + "-" + i, i));
                winners.incrementAndGet();
                winnerRefs.put(i, "REF-" + flight + "-" + i);
            } catch (SeatsUnavailableException expected) {
                losers.incrementAndGet();
            } catch (Throwable other) {
                unexpected.add(other);
            }
        });

        assertTrue(unexpected.isEmpty(), "unexpected errors: " + unexpected);
        assertEquals(1, winners.get(), "exactly one user may hold the seat");
        assertEquals(threads - 1, losers.get());
        SeatInstance stored = repository.findById(seat.getId()).orElseThrow();
        assertEquals(SeatStatus.HELD, stored.getStatus());
        assertEquals(winnerRefs.values().iterator().next(), stored.getHoldRef());
    }

    @Test
    void overlappingMultiSeatHoldsAreAllOrNothingAndNeverDeadlock() throws Exception {
        long flight = FLIGHT_IDS.incrementAndGet();
        List<SeatInstance> seats = seed(flight, 4);
        long a = seats.get(0).getId(), b = seats.get(1).getId(), c = seats.get(2).getId(), d = seats.get(3).getId();
        // Requests deliberately list seats in conflicting orders.
        List<List<Long>> patterns = List.of(List.of(a, b, c), List.of(c, b, a), List.of(d, b), List.of(c, d), List.of(b, a));
        String deadlocksBefore = latestDeadlock();

        int threads = 60;
        Map<String, List<Long>> succeeded = new ConcurrentHashMap<>();
        Set<String> failed = ConcurrentHashMap.newKeySet();
        List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());

        race(threads, i -> {
            String ref = "MULTI-" + flight + "-" + i;
            List<Long> wanted = patterns.get(i % patterns.size());
            try {
                holdService.hold(hold(flight, wanted, ref, i));
                succeeded.put(ref, wanted);
            } catch (SeatsUnavailableException expected) {
                failed.add(ref);
            } catch (Throwable other) {
                unexpected.add(other);
            }
        });

        assertTrue(unexpected.isEmpty(), "unexpected errors: " + unexpected);
        assertFalse(succeeded.isEmpty());

        Map<Long, String> ownerOfSeat = new HashMap<>();
        repository.findAllById(List.of(a, b, c, d)).forEach(seat -> ownerOfSeat.put(seat.getId(), seat.getHoldRef()));
        // All-or-nothing: every winner holds ALL its seats...
        succeeded.forEach((ref, wanted) -> wanted.forEach(id -> assertEquals(ref, ownerOfSeat.get(id))));
        // ...and no loser holds ANY seat (rollback undid partial claims).
        assertTrue(ownerOfSeat.values().stream().filter(java.util.Objects::nonNull).noneMatch(failed::contains));
        // No seat is claimed by two winners.
        Set<Long> claimed = new HashSet<>();
        succeeded.values().forEach(wanted -> wanted.forEach(id -> assertTrue(claimed.add(id), "seat " + id + " held twice")));
        // Sorted lock order: InnoDB reported no new deadlock.
        assertEquals(deadlocksBefore, latestDeadlock(), "a deadlock was detected during the race");
    }

    @Test
    void expiredHoldIsFreeImmediatelyWithoutTheSweeper() {
        long flight = FLIGHT_IDS.incrementAndGet();
        SeatInstance seat = seed(flight, 1).get(0);
        jdbc.update("UPDATE seat_instances SET status='HELD', hold_ref='OLD-HOLD-1', held_by_user_id=1, held_until=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), seat.getId());

        holdService.hold(hold(flight, List.of(seat.getId()), "NEW-HOLD-" + flight, 2));

        assertEquals("NEW-HOLD-" + flight, repository.findById(seat.getId()).orElseThrow().getHoldRef());
    }

    @Test
    void concurrentDuplicateConfirmsAllSucceedAndBookOnce() throws Exception {
        long flight = FLIGHT_IDS.incrementAndGet();
        List<SeatInstance> seats = seed(flight, 2);
        List<Long> ids = seats.stream().map(SeatInstance::getId).toList();
        String ref = "CONFIRM-" + flight;
        holdService.hold(hold(flight, ids, ref, 7));

        AtomicInteger ok = new AtomicInteger();
        AtomicLong totalAffected = new AtomicLong();
        List<Throwable> unexpected = Collections.synchronizedList(new ArrayList<>());
        race(10, i -> {
            try {
                ConfirmSeatsRequest request = new ConfirmSeatsRequest();
                request.setHoldRef(ref);
                request.setSeatInstanceIds(ids);
                totalAffected.addAndGet(holdService.confirm(request).affectedSeats());
                ok.incrementAndGet();
            } catch (Throwable other) {
                unexpected.add(other);
            }
        });

        assertTrue(unexpected.isEmpty(), "unexpected errors: " + unexpected);
        assertEquals(10, ok.get(), "retries of the same confirm must all succeed");
        assertEquals(2, totalAffected.get(), "the seats were moved to BOOKED exactly once");
        repository.findAllById(ids).forEach(seat -> assertEquals(SeatStatus.BOOKED, seat.getStatus()));
    }

    // ------------------------------------------------------------------ helpers

    private interface Task {
        void run(int index) throws Exception;
    }

    /** Starts all threads at the same instant to maximise contention. */
    private static void race(int threads, Task task) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            int index = i;
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    task.run(index);
                } catch (Exception ignored) {
                    // each task records its own outcome
                } finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        start.countDown();
        assertTrue(done.await(120, TimeUnit.SECONDS), "race did not finish in time");
        pool.shutdownNow();
    }

    private List<SeatInstance> seed(long flightInstanceId, int count) {
        List<SeatInstance> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            SeatInstance seat = new SeatInstance();
            seat.setFlightInstanceId(flightInstanceId);
            seat.setAirlineId(1L);
            seat.setSeatMapId(1L);
            seat.setSeatId(1000L + i);
            seat.setSeatNumber((i + 1) + "A");
            seat.setRowNumber(i + 1);
            seat.setCabinClass(CabinClass.ECONOMY);
            seat.setSeatType(SeatType.WINDOW);
            rows.add(seat);
        }
        return repository.saveAll(rows);
    }

    private static HoldSeatsRequest hold(long flight, List<Long> ids, String ref, long userId) {
        HoldSeatsRequest request = new HoldSeatsRequest();
        request.setFlightInstanceId(flight);
        request.setSeatInstanceIds(ids);
        request.setHoldRef(ref);
        request.setUserId(userId);
        return request;
    }

    /** The "LATEST DETECTED DEADLOCK" section of InnoDB status (empty if none ever happened). */
    private String latestDeadlock() {
        String status = jdbc.queryForObject("SHOW ENGINE INNODB STATUS", (rs, row) -> rs.getString("Status"));
        if (status == null) return "";
        int start = status.indexOf("LATEST DETECTED DEADLOCK");
        if (start < 0) return "";
        int end = status.indexOf("------------\nTRANSACTIONS", start);
        return end < 0 ? status.substring(start) : status.substring(start, end);
    }
}
