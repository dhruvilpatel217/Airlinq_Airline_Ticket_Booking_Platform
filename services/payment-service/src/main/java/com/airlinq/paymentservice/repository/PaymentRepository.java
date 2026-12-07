package com.airlinq.paymentservice.repository;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {
    Optional<Payment> findByPaymentRef(String paymentRef);

    Optional<Payment> findByGatewayOrderId(String gatewayOrderId);

    Optional<Payment> findByOpenOrderKey(String openOrderKey);

    Optional<Payment> findFirstByBookingRefAndStatusIn(String bookingRef, Collection<PaymentStatus> statuses);

    Page<Payment> findByUserId(Long userId, Pageable pageable);

    Optional<Payment> findByGatewayPaymentId(String gatewayPaymentId);

    /**
     * CREATED (or FAILED: a customer can retry on the same Razorpay order after a declined card)
     * -> CAPTURED. Exactly one of (checkout verify, webhook) wins; the other sees 0 rows.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = :captured, p.gatewayPaymentId = :gatewayPaymentId, p.openOrderKey = NULL,
                   p.failureReason = NULL, p.capturedAt = :now, p.updatedAt = :now, p.version = p.version + 1
             WHERE p.id = :id AND p.status IN :from
            """)
    int markCaptured(@Param("id") Long id, @Param("gatewayPaymentId") String gatewayPaymentId, @Param("now") Instant now,
                     @Param("from") Collection<PaymentStatus> from, @Param("captured") PaymentStatus captured);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = :failed, p.failureReason = :reason, p.openOrderKey = NULL,
                   p.updatedAt = :now, p.version = p.version + 1
             WHERE p.id = :id AND p.status = :created
            """)
    int markFailed(@Param("id") Long id, @Param("reason") String reason, @Param("now") Instant now,
                   @Param("created") PaymentStatus created, @Param("failed") PaymentStatus failed);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = :refundPending, p.refundId = :refundId, p.updatedAt = :now, p.version = p.version + 1
             WHERE p.id = :id AND p.status = :captured
            """)
    int markRefundPending(@Param("id") Long id, @Param("refundId") String refundId, @Param("now") Instant now,
                          @Param("captured") PaymentStatus captured, @Param("refundPending") PaymentStatus refundPending);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = :refunded, p.refundId = COALESCE(:refundId, p.refundId), p.refundedAt = :now,
                   p.updatedAt = :now, p.version = p.version + 1
             WHERE p.id = :id AND p.status IN :from
            """)
    int markRefunded(@Param("id") Long id, @Param("refundId") String refundId, @Param("now") Instant now,
                     @Param("from") Collection<PaymentStatus> from, @Param("refunded") PaymentStatus refunded);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.bookingOutcome = :outcome, p.updatedAt = :now, p.version = p.version + 1
             WHERE p.id = :id
            """)
    int setBookingOutcome(@Param("id") Long id, @Param("outcome") BookingOutcome outcome, @Param("now") Instant now);
}
