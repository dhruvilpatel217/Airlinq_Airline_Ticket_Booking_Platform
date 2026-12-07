package com.airlinq.seatservice.repository;

import com.airlinq.seatservice.entity.SeatInstance;
import com.airlinq.seatservice.enums.SeatStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * Every status change is ONE conditional UPDATE. The WHERE clause encodes "which states may
 * move to the new state", and the returned row count tells the caller whether it won.
 *
 * Why this is race-free: InnoDB takes an exclusive row lock for the UPDATE and evaluates the
 * WHERE clause against the latest committed row. If two transactions target the same seat, the
 * second waits for the first to commit, re-reads the row, sees status = HELD, and matches 0 rows.
 * There is no window between "check" and "write" because they are the same statement.
 *
 * (The naive alternative "findById -> if AVAILABLE -> save" lets both transactions read
 * AVAILABLE before either writes: a double booking.)
 *
 * Bulk UPDATEs bypass JPA lifecycle callbacks, so version and updatedAt are set explicitly.
 */
public interface SeatInstanceRepository extends JpaRepository<SeatInstance, Long> {

    long countByFlightInstanceId(Long flightInstanceId);

    boolean existsBySeatMapId(Long seatMapId);

    List<SeatInstance> findByFlightInstanceIdOrderByRowNumberAscSeatNumberAsc(Long flightInstanceId);

    long countByIdInAndHoldRefAndStatus(Collection<Long> ids, String holdRef, SeatStatus status);

    /**
     * Claim one seat. Wins if the seat is AVAILABLE, or HELD but expired (lazy expiry), or
     * already HELD by this same hold (idempotent retry, which also extends the hold).
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE SeatInstance s
               SET s.status = :held, s.holdRef = :holdRef, s.heldByUserId = :userId, s.heldUntil = :heldUntil,
                   s.version = s.version + 1, s.updatedAt = :updatedAt
             WHERE s.id = :id
               AND s.flightInstanceId = :flightInstanceId
               AND (s.status = :available
                    OR (s.status = :held AND s.heldUntil <= :now)
                    OR (s.status = :held AND s.holdRef = :holdRef AND s.heldByUserId = :userId))
            """)
    int tryHold(@Param("id") Long id,
                @Param("flightInstanceId") Long flightInstanceId,
                @Param("holdRef") String holdRef,
                @Param("userId") Long userId,
                @Param("heldUntil") Instant heldUntil,
                @Param("now") Instant now,
                @Param("updatedAt") LocalDateTime updatedAt,
                @Param("held") SeatStatus held,
                @Param("available") SeatStatus available);

    /**
     * HELD -> BOOKED for seats held by this hold. Expiry is deliberately NOT checked: if the
     * hold expired but nobody else took the seat (hold_ref still ours), a late payment still
     * gets its seat. If someone else took it, hold_ref differs and the row does not match.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE SeatInstance s
               SET s.status = :booked, s.heldUntil = NULL, s.version = s.version + 1, s.updatedAt = :updatedAt
             WHERE s.id IN :ids AND s.holdRef = :holdRef AND s.status = :held
            """)
    int confirm(@Param("ids") Collection<Long> ids,
                @Param("holdRef") String holdRef,
                @Param("updatedAt") LocalDateTime updatedAt,
                @Param("held") SeatStatus held,
                @Param("booked") SeatStatus booked);

    /** Frees every seat in {@code fromStatus} that belongs to this hold reference. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE SeatInstance s
               SET s.status = :available, s.holdRef = NULL, s.heldByUserId = NULL, s.heldUntil = NULL,
                   s.version = s.version + 1, s.updatedAt = :updatedAt
             WHERE s.holdRef = :holdRef AND s.status = :fromStatus
            """)
    int freeByHoldRef(@Param("holdRef") String holdRef,
                      @Param("fromStatus") SeatStatus fromStatus,
                      @Param("updatedAt") LocalDateTime updatedAt,
                      @Param("available") SeatStatus available);

    /** Owner takes a seat out of sale. Allowed from AVAILABLE or an expired hold. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE SeatInstance s
               SET s.status = :blocked, s.holdRef = NULL, s.heldByUserId = NULL, s.heldUntil = NULL,
                   s.version = s.version + 1, s.updatedAt = :updatedAt
             WHERE s.id = :id AND s.airlineId = :airlineId
               AND (s.status = :available OR (s.status = :held AND s.heldUntil <= :now))
            """)
    int block(@Param("id") Long id,
              @Param("airlineId") Long airlineId,
              @Param("now") Instant now,
              @Param("updatedAt") LocalDateTime updatedAt,
              @Param("available") SeatStatus available,
              @Param("held") SeatStatus held,
              @Param("blocked") SeatStatus blocked);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE SeatInstance s
               SET s.status = :available, s.version = s.version + 1, s.updatedAt = :updatedAt
             WHERE s.id = :id AND s.airlineId = :airlineId AND s.status = :blocked
            """)
    int unblock(@Param("id") Long id,
                @Param("airlineId") Long airlineId,
                @Param("updatedAt") LocalDateTime updatedAt,
                @Param("available") SeatStatus available,
                @Param("blocked") SeatStatus blocked);

    /** Housekeeping only: correctness never depends on this running (see tryHold). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE SeatInstance s
               SET s.status = :available, s.holdRef = NULL, s.heldByUserId = NULL, s.heldUntil = NULL,
                   s.version = s.version + 1, s.updatedAt = :updatedAt
             WHERE s.status = :held AND s.heldUntil < :cutoff
            """)
    int releaseExpiredHolds(@Param("cutoff") Instant cutoff,
                            @Param("updatedAt") LocalDateTime updatedAt,
                            @Param("held") SeatStatus held,
                            @Param("available") SeatStatus available);
}
