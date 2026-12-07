package com.airlinq.bookingservice.repository;

import com.airlinq.bookingservice.entity.Booking;
import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * State transitions are conditional UPDATEs ("... WHERE status IN :from"). The returned row count
 * says whether THIS caller performed the transition. Payment confirmation, the expiry job and a
 * user cancel can race on the same booking; exactly one of them wins, the others see 0 rows and
 * re-read the booking to decide what to do.
 */
public interface BookingRepository extends JpaRepository<Booking, Long> {

    @EntityGraph(attributePaths = "passengers")
    Optional<Booking> findWithPassengersByBookingRef(String bookingRef);

    @EntityGraph(attributePaths = "passengers")
    Optional<Booking> findWithPassengersById(Long id);

    @EntityGraph(attributePaths = "passengers")
    Optional<Booking> findWithPassengersByUserIdAndIdempotencyKey(Long userId, String idempotencyKey);

    Page<Booking> findByUserId(Long userId, Pageable pageable);

    List<Booking> findByStatusAndExpiresAtLessThanEqual(BookingStatus status, Instant now, Pageable pageable);

    List<Booking> findByStatusAndCreatedAtBefore(BookingStatus status, Instant cutoff, Pageable pageable);

    List<Booking> findBySeatSyncActionNot(SeatSyncAction action, Pageable pageable);

    /** Paid bookings that owe a refund which payment-service has not accepted yet. */
    List<Booking> findByRefundRequiredTrueAndRefundRequestedAtIsNullAndPaymentIdIsNotNull(Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.refundRequestedAt = :now, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.refundRequestedAt IS NULL
            """)
    int markRefundRequested(@Param("id") Long id, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = :to, b.expiresAt = :expiresAt, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.status = :from
            """)
    int markPaymentPending(@Param("id") Long id, @Param("expiresAt") Instant expiresAt, @Param("now") Instant now,
                           @Param("from") BookingStatus from, @Param("to") BookingStatus to);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = :to, b.failureReason = :reason, b.refundRequired = :refundRequired,
                   b.seatSyncAction = :seatSync, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.status IN :from
            """)
    int markFailed(@Param("id") Long id, @Param("from") Collection<BookingStatus> from, @Param("reason") String reason,
                   @Param("refundRequired") boolean refundRequired, @Param("seatSync") SeatSyncAction seatSync,
                   @Param("now") Instant now, @Param("to") BookingStatus to);

    /** Only if still unpaid AND really past the deadline (guards against a stale read by the job). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = :to, b.seatSyncAction = :seatSync, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.status = :from AND b.expiresAt <= :now
            """)
    int markExpired(@Param("id") Long id, @Param("now") Instant now, @Param("seatSync") SeatSyncAction seatSync,
                    @Param("from") BookingStatus from, @Param("to") BookingStatus to);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = :to, b.paymentId = :paymentId, b.confirmedAt = :now, b.failureReason = NULL,
                   b.seatSyncAction = :noSync, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.status IN :from
            """)
    int markConfirmed(@Param("id") Long id, @Param("paymentId") String paymentId, @Param("now") Instant now,
                      @Param("from") Collection<BookingStatus> from, @Param("to") BookingStatus to,
                      @Param("noSync") SeatSyncAction noSync);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.status = :to, b.cancelledAt = :now, b.refundRequired = :refundRequired,
                   b.seatSyncAction = :seatSync, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.status IN :from
            """)
    int markCancelled(@Param("id") Long id, @Param("from") Collection<BookingStatus> from,
                      @Param("refundRequired") boolean refundRequired, @Param("seatSync") SeatSyncAction seatSync,
                      @Param("now") Instant now, @Param("to") BookingStatus to);

    /** Seats must be given back AND the captured money returned (payment hit a dead booking). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.seatSyncAction = :action, b.refundRequired = true,
                   b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id
            """)
    int setSeatSyncAndRequireRefund(@Param("id") Long id, @Param("action") SeatSyncAction action, @Param("now") Instant now);

    /** Clears only the action that was actually executed (a newer one set meanwhile survives). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Booking b SET b.seatSyncAction = :none, b.updatedAt = :now, b.version = b.version + 1
             WHERE b.id = :id AND b.seatSyncAction = :executed
            """)
    int clearSeatSync(@Param("id") Long id, @Param("executed") SeatSyncAction executed,
                      @Param("none") SeatSyncAction none, @Param("now") Instant now);
}
