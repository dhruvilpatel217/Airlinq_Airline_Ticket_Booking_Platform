package com.airlinq.paymentservice.service.impl;

import com.airlinq.paymentservice.client.BookingClient;
import com.airlinq.paymentservice.client.dto.BookingView;
import com.airlinq.paymentservice.dto.request.CreateOrderRequest;
import com.airlinq.paymentservice.dto.request.RefundRequest;
import com.airlinq.paymentservice.dto.request.VerifyPaymentRequest;
import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.dto.response.PageResponse;
import com.airlinq.paymentservice.dto.response.PaymentResponse;
import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.PaymentStatus;
import com.airlinq.paymentservice.exception.InvalidSignatureException;
import com.airlinq.paymentservice.exception.ResourceNotFoundException;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.outbox.OutboxRelay;
import com.airlinq.paymentservice.repository.PaymentRepository;
import com.airlinq.paymentservice.service.PaymentMapper;
import com.airlinq.paymentservice.service.PaymentService;
import com.airlinq.paymentservice.service.PaymentStateStore;
import com.airlinq.paymentservice.util.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;

@Service
public class PaymentServiceImpl implements PaymentService {
    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);
    private static final char[] REF_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    private static final EnumSet<PaymentStatus> REFUNDABLE = EnumSet.of(PaymentStatus.CAPTURED, PaymentStatus.REFUND_PENDING, PaymentStatus.REFUNDED);

    private final PaymentRepository payments;
    private final PaymentStateStore stateStore;
    private final PaymentGateway gateway;
    private final BookingClient bookingClient;
    private final OutboxRelay relay;
    private final CurrentUser currentUser;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public PaymentServiceImpl(PaymentRepository payments, PaymentStateStore stateStore, PaymentGateway gateway,
                              BookingClient bookingClient, OutboxRelay relay, CurrentUser currentUser, Clock clock) {
        this.payments = payments;
        this.stateStore = stateStore;
        this.gateway = gateway;
        this.bookingClient = bookingClient;
        this.relay = relay;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @Override
    public OrderResponse createOrder(CreateOrderRequest request) {
        Long userId = currentUser.requireId();
        BookingView booking = bookingClient.getBooking(request.getBookingRef());
        if (!booking.userId().equals(userId)) throw new ResourceNotFoundException("BOOKING_NOT_FOUND");
        if (!"PAYMENT_PENDING".equals(booking.status())) throw new IllegalStateException("BOOKING_NOT_PAYABLE_" + booking.status());
        Instant now = clock.instant();
        if (booking.expiresAt() == null || !booking.expiresAt().isAfter(now)) throw new IllegalStateException("BOOKING_PAYMENT_WINDOW_CLOSED");

        // Reuse the open order: a double click or page refresh must not create a second order.
        var open = payments.findByOpenOrderKey(booking.bookingRef());
        if (open.isPresent()) return PaymentMapper.toOrder(open.get(), gateway.publicKeyId());

        BigDecimal amount = booking.totalAmount().setScale(2, RoundingMode.UNNECESSARY);
        long amountMinor = amount.movePointRight(2).longValueExact();
        PaymentGateway.GatewayOrder order = gateway.createOrder(amountMinor, booking.currency(), booking.bookingRef());

        Payment payment = new Payment();
        payment.setPaymentRef(newPaymentRef());
        payment.setBookingRef(booking.bookingRef());
        payment.setUserId(userId);
        payment.setAmount(amount);
        payment.setAmountMinor(amountMinor);
        payment.setCurrency(booking.currency());
        payment.setGateway(gateway.name());
        payment.setGatewayOrderId(order.orderId());
        payment.setOpenOrderKey(booking.bookingRef());
        payment.setCreatedAt(now);
        try {
            return PaymentMapper.toOrder(payments.saveAndFlush(payment), gateway.publicKeyId());
        } catch (DataIntegrityViolationException concurrentCreate) {
            // Two clicks raced: the other request's order won the unique open_order_key. Ours is an
            // unused gateway order that will simply never be paid.
            return payments.findByOpenOrderKey(booking.bookingRef())
                    .map(winner -> PaymentMapper.toOrder(winner, gateway.publicKeyId()))
                    .orElseThrow(() -> new IllegalStateException("PAYMENT_ORDER_CONFLICT"));
        }
    }

    @Override
    public PaymentResponse verify(VerifyPaymentRequest request) {
        Long userId = currentUser.requireId();
        Payment payment = payments.findByGatewayOrderId(request.getRazorpayOrderId())
                .filter(found -> found.getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("PAYMENT_NOT_FOUND"));
        if (!gateway.isValidPaymentSignature(request.getRazorpayOrderId(), request.getRazorpayPaymentId(), request.getRazorpaySignature())) {
            log.warn("Invalid checkout signature for order {}", request.getRazorpayOrderId());
            throw new InvalidSignatureException("INVALID_PAYMENT_SIGNATURE");
        }
        capture(payment, request.getRazorpayPaymentId());
        return PaymentMapper.toResponse(reload(payment.getId()));
    }

    /**
     * Shared by the checkout callback and the webhook. Whichever arrives first captures; the
     * second sees the payment already CAPTURED with the same gateway payment id: a no-op.
     */
    public void capture(Payment payment, String gatewayPaymentId) {
        if (stateStore.captureAndEnqueueConfirm(payment.getId(), gatewayPaymentId)) {
            relay.deliverNow(payment.getId(), OutboxEventType.CONFIRM_BOOKING);
            return;
        }
        Payment current = reload(payment.getId());
        if (gatewayPaymentId.equals(current.getGatewayPaymentId())) {
            relay.deliverNow(payment.getId(), OutboxEventType.CONFIRM_BOOKING); // harmless if already delivered
            return;
        }
        // A second, different successful payment for the same order: needs reconciliation.
        log.error("Order {} already captured by {}, ignoring second capture {}", current.getGatewayOrderId(),
                current.getGatewayPaymentId(), gatewayPaymentId);
        throw new IllegalStateException("ORDER_ALREADY_CAPTURED");
    }

    @Override
    public PaymentResponse getByRef(String paymentRef) {
        Long userId = currentUser.requireId();
        return payments.findByPaymentRef(paymentRef)
                .filter(payment -> payment.getUserId().equals(userId) || currentUser.isAdmin())
                .map(PaymentMapper::toResponse)
                .orElseThrow(() -> new ResourceNotFoundException("PAYMENT_NOT_FOUND"));
    }

    @Override
    public PageResponse<PaymentResponse> getMyPayments(int page, int size) {
        if (page < 0 || size < 1 || size > 50) throw new IllegalArgumentException("INVALID_PAGE_REQUEST");
        Page<Payment> result = payments.findByUserId(currentUser.requireId(),
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")));
        return PageResponse.<PaymentResponse>builder()
                .content(result.map(PaymentMapper::toResponse).getContent())
                .page(result.getNumber()).size(result.getSize()).totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages()).last(result.isLast()).build();
    }

    @Override
    public PaymentResponse requestRefund(RefundRequest request) {
        Payment payment = payments.findByPaymentRef(request.getPaymentRef())
                .filter(found -> found.getBookingRef().equals(request.getBookingRef()))
                .orElseThrow(() -> new ResourceNotFoundException("PAYMENT_NOT_FOUND"));
        if (!REFUNDABLE.contains(payment.getStatus())) throw new IllegalStateException("PAYMENT_NOT_REFUNDABLE_" + payment.getStatus());
        stateStore.enqueueRefund(payment.getId());
        relay.deliverNow(payment.getId(), OutboxEventType.REFUND_PAYMENT);
        return PaymentMapper.toResponse(reload(payment.getId()));
    }

    private Payment reload(Long id) {
        return payments.findById(id).orElseThrow(() -> new ResourceNotFoundException("PAYMENT_NOT_FOUND"));
    }

    private String newPaymentRef() {
        StringBuilder ref = new StringBuilder("PAY");
        for (int i = 0; i < 12; i++) ref.append(REF_ALPHABET[random.nextInt(REF_ALPHABET.length)]);
        return ref.toString();
    }
}
