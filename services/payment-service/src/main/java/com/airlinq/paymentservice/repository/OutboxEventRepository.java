package com.airlinq.paymentservice.repository;

import com.airlinq.paymentservice.entity.OutboxEvent;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.OutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Lease-based work queue on a plain table, safe with many relay instances:
 *   1. read candidate ids (no locks)
 *   2. CLAIM each with a conditional UPDATE (lease); only one instance matches the row
 *   3. process it OUTSIDE any transaction (it calls other services)
 *   4. complete / reschedule conditionally on "still claimed by me"
 * If an instance dies mid-way, its lease simply expires and another instance picks the row up.
 * (SELECT ... FOR UPDATE SKIP LOCKED also works, but holds the row lock for the whole remote
 * call; a lease never keeps a transaction open across the network.)
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    Optional<OutboxEvent> findByPaymentIdAndEventType(Long paymentId, OutboxEventType eventType);

    @Query("""
            SELECT e.id FROM OutboxEvent e
             WHERE e.status = :pending AND e.nextAttemptAt <= :now
               AND (e.lockedUntil IS NULL OR e.lockedUntil < :now)
             ORDER BY e.nextAttemptAt
            """)
    List<Long> findDueIds(@Param("pending") OutboxStatus pending, @Param("now") Instant now, Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e SET e.lockedBy = :owner, e.lockedUntil = :leaseUntil, e.updatedAt = :now
             WHERE e.id = :id AND e.status = :pending AND e.nextAttemptAt <= :now
               AND (e.lockedUntil IS NULL OR e.lockedUntil < :now)
            """)
    int tryClaim(@Param("id") Long id, @Param("owner") String owner, @Param("leaseUntil") Instant leaseUntil,
                 @Param("now") Instant now, @Param("pending") OutboxStatus pending);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e SET e.status = :done, e.attempts = e.attempts + 1, e.lockedUntil = NULL,
                   e.lastError = NULL, e.updatedAt = :now
             WHERE e.id = :id AND e.lockedBy = :owner AND e.status = :pending
            """)
    int markDone(@Param("id") Long id, @Param("owner") String owner, @Param("now") Instant now,
                 @Param("pending") OutboxStatus pending, @Param("done") OutboxStatus done);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e SET e.attempts = e.attempts + 1, e.nextAttemptAt = :nextAttemptAt, e.lockedUntil = NULL,
                   e.lastError = :error, e.updatedAt = :now
             WHERE e.id = :id AND e.lockedBy = :owner AND e.status = :pending
            """)
    int reschedule(@Param("id") Long id, @Param("owner") String owner, @Param("nextAttemptAt") Instant nextAttemptAt,
                   @Param("error") String error, @Param("now") Instant now, @Param("pending") OutboxStatus pending);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE OutboxEvent e SET e.status = :dead, e.attempts = e.attempts + 1, e.lockedUntil = NULL,
                   e.lastError = :error, e.updatedAt = :now
             WHERE e.id = :id AND e.lockedBy = :owner AND e.status = :pending
            """)
    int markDead(@Param("id") Long id, @Param("owner") String owner, @Param("error") String error, @Param("now") Instant now,
                 @Param("pending") OutboxStatus pending, @Param("dead") OutboxStatus dead);
}
