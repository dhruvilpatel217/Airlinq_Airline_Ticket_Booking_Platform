package com.airlinq.bookingservice.repository;

import com.airlinq.bookingservice.entity.BookingOutboxEvent;
import com.airlinq.bookingservice.enums.OutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface BookingOutboxRepository extends JpaRepository<BookingOutboxEvent, Long> {

    @Query("""
            SELECT e.id FROM BookingOutboxEvent e
             WHERE e.status = :pending AND e.nextAttemptAt <= :now
               AND (e.lockedUntil IS NULL OR e.lockedUntil < :now)
             ORDER BY e.nextAttemptAt, e.id
            """)
    List<Long> findDueIds(@Param("pending") OutboxStatus pending, @Param("now") Instant now, Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE BookingOutboxEvent e SET e.lockedBy = :owner, e.lockedUntil = :leaseUntil, e.updatedAt = :now
             WHERE e.id = :id AND e.status = :pending AND e.nextAttemptAt <= :now
               AND (e.lockedUntil IS NULL OR e.lockedUntil < :now)
            """)
    int tryClaim(@Param("id") Long id, @Param("owner") String owner, @Param("leaseUntil") Instant leaseUntil,
                 @Param("now") Instant now, @Param("pending") OutboxStatus pending);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE BookingOutboxEvent e SET e.status = :sent, e.attempts = e.attempts + 1, e.lockedUntil = NULL,
                   e.lastError = NULL, e.updatedAt = :now
             WHERE e.id = :id AND e.lockedBy = :owner AND e.status = :pending
            """)
    int markSent(@Param("id") Long id, @Param("owner") String owner, @Param("now") Instant now,
                 @Param("pending") OutboxStatus pending, @Param("sent") OutboxStatus sent);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE BookingOutboxEvent e SET e.attempts = e.attempts + 1, e.nextAttemptAt = :nextAttemptAt,
                   e.lockedUntil = NULL, e.lastError = :error, e.updatedAt = :now
             WHERE e.id = :id AND e.lockedBy = :owner AND e.status = :pending
            """)
    int reschedule(@Param("id") Long id, @Param("owner") String owner, @Param("nextAttemptAt") Instant nextAttemptAt,
                   @Param("error") String error, @Param("now") Instant now, @Param("pending") OutboxStatus pending);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE BookingOutboxEvent e SET e.status = :dead, e.attempts = e.attempts + 1, e.lockedUntil = NULL,
                   e.lastError = :error, e.updatedAt = :now
             WHERE e.id = :id AND e.lockedBy = :owner AND e.status = :pending
            """)
    int markDead(@Param("id") Long id, @Param("owner") String owner, @Param("error") String error, @Param("now") Instant now,
                 @Param("pending") OutboxStatus pending, @Param("dead") OutboxStatus dead);
}
