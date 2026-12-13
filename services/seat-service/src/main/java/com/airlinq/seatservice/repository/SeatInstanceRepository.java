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

public interface SeatInstanceRepository extends JpaRepository<SeatInstance, Long> {

    long countByFlightInstanceId(Long flightInstanceId);

    boolean existsBySeatMapId(Long seatMapId);

    List<SeatInstance> findByFlightInstanceIdOrderByRowNumberAscSeatNumberAsc(Long flightInstanceId);

    long countByIdInAndHoldRefAndStatus(Collection<Long> ids, String holdRef, SeatStatus status);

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

    // expiry deliberately not checked: a late payment keeps a seat nobody took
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
