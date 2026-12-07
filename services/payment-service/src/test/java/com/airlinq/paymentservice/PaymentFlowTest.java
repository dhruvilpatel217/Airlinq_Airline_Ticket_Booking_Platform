package com.airlinq.paymentservice;

import com.airlinq.paymentservice.client.BookingClient;
import com.airlinq.paymentservice.client.dto.BookingView;
import com.airlinq.paymentservice.client.dto.ConfirmBookingCommand;
import com.airlinq.paymentservice.dto.request.CreateOrderRequest;
import com.airlinq.paymentservice.dto.request.RefundRequest;
import com.airlinq.paymentservice.dto.request.VerifyPaymentRequest;
import com.airlinq.paymentservice.dto.response.OrderResponse;
import com.airlinq.paymentservice.entity.OutboxEvent;
import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.OutboxStatus;
import com.airlinq.paymentservice.enums.PaymentStatus;
import com.airlinq.paymentservice.exception.DownstreamConflictException;
import com.airlinq.paymentservice.exception.InvalidSignatureException;
import com.airlinq.paymentservice.exception.RemoteServiceException;
import com.airlinq.paymentservice.exception.ResourceNotFoundException;
import com.airlinq.paymentservice.gateway.FakeGateway;
import com.airlinq.paymentservice.gateway.HmacSigner;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.outbox.OutboxRelay;
import com.airlinq.paymentservice.repository.OutboxEventRepository;
import com.airlinq.paymentservice.repository.PaymentRepository;
import com.airlinq.paymentservice.service.PaymentService;
import com.airlinq.paymentservice.service.WebhookService;
import com.airlinq.paymentservice.util.CurrentUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Payment flows against REAL MySQL with the real (fake-provider) HMAC signing; only
 * booking-service is mocked. Runs only when DB_PASSWORD is set.
 */
@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "payment.gateway=fake",
        "payment.outbox.enabled=false",
        "spring.datasource.url=jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/airlinq_payment_test_db?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=30",
        "logging.level.org.hibernate.SQL=off"
})
class PaymentFlowTest {
    private static final long USER = 42L;
    private static final BigDecimal TOTAL = new BigDecimal("9750.00");
    private static final AtomicLong SEQ = new AtomicLong(System.nanoTime() % 100_000);

    @MockitoBean BookingClient bookingClient;
    @MockitoBean CurrentUser currentUser;
    @MockitoSpyBean PaymentGateway gateway;

    @Autowired PaymentService paymentService;
    @Autowired WebhookService webhookService;
    @Autowired OutboxRelay relay;
    @Autowired FakeGateway fakeGateway;
    @Autowired PaymentRepository payments;
    @Autowired OutboxEventRepository outbox;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void stubs() {
        when(currentUser.requireId()).thenReturn(USER);
        when(bookingClient.getBooking(anyString())).thenAnswer(call -> new BookingView(call.getArgument(0), USER,
                "PAYMENT_PENDING", TOTAL, "INR", Instant.now().plus(Duration.ofMinutes(10)), null, false));
    }

    // ------------------------------------------------------------ orders

    @Test
    void openOrderIsReusedForTheSameBooking() {
        String booking = bookingRef();
        OrderResponse first = paymentService.createOrder(order(booking));
        OrderResponse second = paymentService.createOrder(order(booking));

        assertEquals(first.paymentRef(), second.paymentRef());
        assertEquals(first.gatewayOrderId(), second.gatewayOrderId());
        assertEquals(975000L, first.amountMinor(), "gateway amounts are in paise");
        verify(gateway, times(1)).createOrder(anyLong(), anyString(), eq(booking));
    }

    @Test
    void cannotPaySomeoneElsesBookingOrOneThatIsNotAwaitingPayment() {
        when(bookingClient.getBooking("AQOTHER1")).thenReturn(new BookingView("AQOTHER1", 99L, "PAYMENT_PENDING", TOTAL, "INR",
                Instant.now().plusSeconds(600), null, false));
        when(bookingClient.getBooking("AQDONE01")).thenReturn(new BookingView("AQDONE01", USER, "CONFIRMED", TOTAL, "INR",
                Instant.now().plusSeconds(600), "PAYX", false));

        assertThrows(ResourceNotFoundException.class, () -> paymentService.createOrder(order("AQOTHER1")));
        assertThrows(IllegalStateException.class, () -> paymentService.createOrder(order("AQDONE01")));
    }

    // ------------------------------------------------------------ capture

    @Test
    void forgedSignatureIsRejectedAndNothingChanges() {
        OrderResponse order = paymentService.createOrder(order(bookingRef()));
        VerifyPaymentRequest forged = verifyRequest(order.gatewayOrderId(), "pay_fake_attacker", "00".repeat(32));

        assertThrows(InvalidSignatureException.class, () -> paymentService.verify(forged));

        assertEquals(PaymentStatus.CREATED, payment(order).getStatus());
        assertTrue(outbox.findByPaymentIdAndEventType(payment(order).getId(), OutboxEventType.CONFIRM_BOOKING).isEmpty());
        verify(bookingClient, never()).confirm(anyString(), any());
    }

    @Test
    void verifiedPaymentIsCapturedAndBookingConfirmed() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.gatewayOrderId());

        var result = paymentService.verify(verifyRequest(checkout));

        assertEquals(PaymentStatus.CAPTURED, result.status());
        assertEquals(BookingOutcome.CONFIRMED, result.bookingOutcome());
        verify(bookingClient).confirm(eq(booking), eq(new ConfirmBookingCommand(order.paymentRef(), TOTAL)));
        assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.CONFIRM_BOOKING).getStatus());
    }

    @Test
    void checkoutCallbackAndWebhookForTheSamePaymentCaptureOnlyOnce() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.gatewayOrderId());
        String eventId = "evt_" + SEQ.incrementAndGet();

        paymentService.verify(verifyRequest(checkout));
        assertTrue(sendWebhook(capturedEvent(order.gatewayOrderId(), checkout.razorpayPaymentId()), eventId));
        assertFalse(sendWebhook(capturedEvent(order.gatewayOrderId(), checkout.razorpayPaymentId()), eventId), "redelivery is skipped");

        verify(bookingClient, times(1)).confirm(eq(booking), any());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payment_outbox WHERE payment_id = ?", Integer.class, payment(order).getId()));
    }

    @Test
    void webhookAloneCapturesWhenTheUserClosedTheTab() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));

        sendWebhook(capturedEvent(order.gatewayOrderId(), "pay_fake_tabclosed" + SEQ.incrementAndGet()), "evt_" + SEQ.incrementAndGet());

        assertEquals(PaymentStatus.CAPTURED, payment(order).getStatus());
        assertEquals(BookingOutcome.CONFIRMED, payment(order).getBookingOutcome());
        verify(bookingClient).confirm(eq(booking), any());
    }

    @Test
    void webhookWithBadSignatureIsRejected() {
        byte[] body = capturedEvent("order_x", "pay_x").getBytes(StandardCharsets.UTF_8);
        assertThrows(InvalidSignatureException.class, () -> webhookService.handle(body, "deadbeef", "evt_bad"));
    }

    @Test
    void declinedAttemptThenSuccessfulRetryOnTheSameOrder() {
        OrderResponse order = paymentService.createOrder(order(bookingRef()));
        sendWebhook("""
                {"event":"payment.failed","payload":{"payment":{"entity":{"id":"pay_fake_declined","order_id":"%s","error_description":"Card declined"}}}}
                """.formatted(order.gatewayOrderId()), "evt_" + SEQ.incrementAndGet());
        assertEquals(PaymentStatus.FAILED, payment(order).getStatus());

        paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.gatewayOrderId())));

        assertEquals(PaymentStatus.CAPTURED, payment(order).getStatus());
    }

    // ------------------------------------------------------------ outbox delivery

    @Test
    void bookingServiceDownIsRetriedWithBackoffThenDelivered() {
        String booking = bookingRef();
        doThrow(new RemoteServiceException("BOOKING_SERVICE_UNAVAILABLE", "booking-service"))
                .doNothing()
                .when(bookingClient).confirm(eq(booking), any());
        OrderResponse order = paymentService.createOrder(order(booking));

        var result = paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.gatewayOrderId())));

        assertEquals(PaymentStatus.CAPTURED, result.status(), "money is captured even though booking-service is down");
        assertEquals(BookingOutcome.PENDING, result.bookingOutcome());
        OutboxEvent pending = event(order, OutboxEventType.CONFIRM_BOOKING);
        assertEquals(OutboxStatus.PENDING, pending.getStatus());
        assertEquals(1, pending.getAttempts());
        assertTrue(pending.getNextAttemptAt().isAfter(Instant.now()), "backoff scheduled");

        makeDue(pending.getId());
        relay.runOnce();

        assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.CONFIRM_BOOKING).getStatus());
        assertEquals(BookingOutcome.CONFIRMED, payment(order).getBookingOutcome());
    }

    @Test
    void bookingRejectsThePaymentSoItIsRefundedExactlyOnce() {
        String booking = bookingRef();
        doThrow(new DownstreamConflictException("SEATS_LOST_AFTER_PAYMENT", Map.of("refundRequired", "true")))
                .when(bookingClient).confirm(eq(booking), any());
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.gatewayOrderId());

        paymentService.verify(verifyRequest(checkout));

        Payment refunded = payment(order);
        assertEquals(PaymentStatus.REFUNDED, refunded.getStatus());
        assertEquals(BookingOutcome.REJECTED, refunded.getBookingOutcome());
        assertNotNull(refunded.getRefundId());
        verify(gateway, times(1)).refund(checkout.razorpayPaymentId(), 975000L, order.paymentRef());

        // booking-service later asks again (e.g. its retry job): no second refund.
        RefundRequest again = new RefundRequest();
        again.setBookingRef(booking);
        again.setPaymentRef(order.paymentRef());
        paymentService.requestRefund(again);
        verify(gateway, times(1)).refund(anyString(), anyLong(), anyString());
    }

    @Test
    void manyRelayInstancesDeliverEachEventExactlyOnce() throws Exception {
        // 6 captured payments whose first delivery fails -> 6 PENDING events.
        List<OrderResponse> orders = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String booking = bookingRef();
            doThrow(new RemoteServiceException("DOWN", "booking-service")).when(bookingClient).confirm(eq(booking), any());
            OrderResponse order = paymentService.createOrder(order(booking));
            paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.gatewayOrderId())));
            makeDue(event(order, OutboxEventType.CONFIRM_BOOKING).getId());
            orders.add(order);
        }
        Map<String, AtomicInteger> deliveries = new ConcurrentHashMap<>();
        doAnswer(call -> {
            deliveries.computeIfAbsent(call.getArgument(0), ref -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(50); // widen the window in which another instance could grab the same event
            return null;
        }).when(bookingClient).confirm(anyString(), any());

        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        race(8, () -> {
            try {
                relay.runOnce();
            } catch (Throwable unexpected) {
                errors.add(unexpected);
            }
        });

        assertTrue(errors.isEmpty(), "unexpected: " + errors);
        for (OrderResponse order : orders) {
            assertEquals(1, deliveries.get(order.bookingRef()).get(), "event for " + order.bookingRef() + " delivered once");
            assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.CONFIRM_BOOKING).getStatus());
        }
    }

    // ------------------------------------------------------------ helpers

    private static String bookingRef() {
        return "AQ" + String.format("%06d", SEQ.incrementAndGet() % 1_000_000);
    }

    private static CreateOrderRequest order(String bookingRef) {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setBookingRef(bookingRef);
        return request;
    }

    private static VerifyPaymentRequest verifyRequest(FakeGateway.CheckoutResult checkout) {
        return verifyRequest(checkout.razorpayOrderId(), checkout.razorpayPaymentId(), checkout.razorpaySignature());
    }

    private static VerifyPaymentRequest verifyRequest(String orderId, String paymentId, String signature) {
        VerifyPaymentRequest request = new VerifyPaymentRequest();
        request.setRazorpayOrderId(orderId);
        request.setRazorpayPaymentId(paymentId);
        request.setRazorpaySignature(signature);
        return request;
    }

    private static String capturedEvent(String orderId, String paymentId) {
        return """
                {"event":"payment.captured","payload":{"payment":{"entity":{"id":"%s","order_id":"%s","status":"captured"}}}}
                """.formatted(paymentId, orderId);
    }

    private boolean sendWebhook(String json, String eventId) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return webhookService.handle(body, HmacSigner.hmacSha256Hex(FakeGateway.WEBHOOK_SECRET, body), eventId);
    }

    private Payment payment(OrderResponse order) {
        return payments.findByPaymentRef(order.paymentRef()).orElseThrow();
    }

    private OutboxEvent event(OrderResponse order, OutboxEventType type) {
        return outbox.findByPaymentIdAndEventType(payment(order).getId(), type).orElseThrow();
    }

    private void makeDue(Long eventId) {
        jdbc.update("UPDATE payment_outbox SET next_attempt_at = ? WHERE id = ?", Timestamp.from(Instant.now().minusSeconds(1)), eventId);
    }

    private static void race(int threads, Runnable task) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    task.run();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(120, TimeUnit.SECONDS));
        pool.shutdownNow();
    }
}
