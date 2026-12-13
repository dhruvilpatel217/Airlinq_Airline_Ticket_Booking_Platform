package com.airlinq.paymentservice;

import com.airlinq.paymentservice.client.BookingClient;
import com.airlinq.paymentservice.client.dto.BookingView;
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
import com.airlinq.paymentservice.exception.InvalidSignatureException;
import com.airlinq.paymentservice.exception.ResourceNotFoundException;
import com.airlinq.paymentservice.gateway.FakeGateway;
import com.airlinq.paymentservice.gateway.HmacSigner;
import com.airlinq.paymentservice.gateway.PaymentGateway;
import com.airlinq.paymentservice.messaging.BookingEventListener;
import com.airlinq.paymentservice.outbox.OutboxRelay;
import com.airlinq.paymentservice.repository.OutboxEventRepository;
import com.airlinq.paymentservice.repository.PaymentRepository;
import com.airlinq.paymentservice.service.PaymentService;
import com.airlinq.paymentservice.service.WebhookService;
import com.airlinq.paymentservice.util.CurrentUser;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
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

@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "payment.gateway=fake",
        "payment.outbox.enabled=false",
        "spring.datasource.url=jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/airlinq_payment_test_db?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=30",
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.auto-create=false",
        "logging.level.org.hibernate.SQL=off"
})
class PaymentFlowTest {
    private static final long USER = 42L;
    private static final BigDecimal TOTAL = new BigDecimal("9750.00");
    private static final AtomicLong SEQ = new AtomicLong(System.nanoTime() % 100_000);
    private static final String TOPIC = "payment-events";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @MockitoBean private BookingClient bookingClient;
    @MockitoBean private CurrentUser currentUser;
    @MockitoBean private KafkaTemplate<String, String> kafka;
    @MockitoSpyBean private PaymentGateway gateway;

    @Autowired private PaymentService paymentService;
    @Autowired private WebhookService webhookService;
    @Autowired private BookingEventListener listener;
    @Autowired private OutboxRelay relay;
    @Autowired private FakeGateway fakeGateway;
    @Autowired private PaymentRepository payments;
    @Autowired private OutboxEventRepository outbox;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void stubs() {
        when(currentUser.requireId()).thenReturn(USER);
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        when(bookingClient.getBooking(anyString())).thenAnswer(call -> new BookingView(call.getArgument(0), USER,
                "PAYMENT_PENDING", TOTAL, "INR", Instant.now().plus(Duration.ofMinutes(10)), null, false));
    }

    @Test
    void openOrderIsReusedForTheSameBooking() {
        String booking = bookingRef();
        OrderResponse first = paymentService.createOrder(order(booking));
        OrderResponse second = paymentService.createOrder(order(booking));

        assertEquals(first.getPaymentRef(), second.getPaymentRef());
        assertEquals(first.getGatewayOrderId(), second.getGatewayOrderId());
        assertEquals(975000L, first.getAmountMinor(), "gateway amounts are in paise");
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

    @Test
    void forgedSignatureIsRejectedAndNothingChanges() {
        OrderResponse order = paymentService.createOrder(order(bookingRef()));
        VerifyPaymentRequest forged = verifyRequest(order.getGatewayOrderId(), "pay_fake_attacker", "00".repeat(32));

        assertThrows(InvalidSignatureException.class, () -> paymentService.verify(forged));

        assertEquals(PaymentStatus.CREATED, payment(order).getStatus());
        assertTrue(outbox.findByPaymentIdAndEventType(payment(order).getId(), OutboxEventType.PAYMENT_CAPTURED).isEmpty());
        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void verifiedPaymentIsCapturedAndBookingConfirmed() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.getGatewayOrderId());

        var result = paymentService.verify(verifyRequest(checkout));

        assertEquals(PaymentStatus.CAPTURED, result.getStatus());
        assertEquals(BookingOutcome.PENDING, result.getBookingOutcome());
        assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.PAYMENT_CAPTURED).getStatus());

        listener.onBookingEvent(bookingEvent("BOOKING_CONFIRMED", booking, order.getPaymentRef()));
        listener.onBookingEvent(bookingEvent("BOOKING_CONFIRMED", booking, order.getPaymentRef()));

        assertEquals(BookingOutcome.CONFIRMED, payment(order).getBookingOutcome());
        assertEquals(PaymentStatus.CAPTURED, payment(order).getStatus());
    }

    @Test
    void capturePublishesExactlyOnePaymentCapturedEvent() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));

        paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.getGatewayOrderId())));

        List<JsonNode> events = published(booking, "PAYMENT_CAPTURED");
        assertEquals(1, events.size());
        JsonNode event = events.get(0);
        assertEquals("PAYMENT_CAPTURED:" + order.getPaymentRef(), event.path("eventId").asString());
        assertEquals(booking, event.path("bookingRef").asString());
        assertEquals(order.getPaymentRef(), event.path("paymentRef").asString());
        assertEquals(USER, event.path("userId").asLong());
        assertEquals(0, TOTAL.compareTo(event.path("amount").decimalValue()));
        assertEquals("INR", event.path("currency").asString());
        assertNotNull(Instant.parse(event.path("occurredAt").asString()));
        assertFalse(event.has("refundId"));
    }

    @Test
    void checkoutCallbackAndWebhookForTheSamePaymentCaptureOnlyOnce() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.getGatewayOrderId());
        String eventId = "evt_" + SEQ.incrementAndGet();

        paymentService.verify(verifyRequest(checkout));
        assertTrue(sendWebhook(capturedEvent(order.getGatewayOrderId(), checkout.getRazorpayPaymentId()), eventId));
        assertFalse(sendWebhook(capturedEvent(order.getGatewayOrderId(), checkout.getRazorpayPaymentId()), eventId), "redelivery is skipped");

        assertEquals(1, published(booking, "PAYMENT_CAPTURED").size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payment_outbox WHERE payment_id = ?", Integer.class, payment(order).getId()));
    }

    @Test
    void webhookAloneCapturesWhenTheUserClosedTheTab() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));

        sendWebhook(capturedEvent(order.getGatewayOrderId(), "pay_fake_tabclosed" + SEQ.incrementAndGet()), "evt_" + SEQ.incrementAndGet());

        assertEquals(PaymentStatus.CAPTURED, payment(order).getStatus());
        assertEquals(1, published(booking, "PAYMENT_CAPTURED").size());
    }

    @Test
    void webhookWithBadSignatureIsRejected() {
        byte[] body = capturedEvent("order_x", "pay_x").getBytes(StandardCharsets.UTF_8);
        assertThrows(InvalidSignatureException.class, () -> webhookService.handle(body, "deadbeef", "evt_bad"));
    }

    @Test
    void declinedAttemptThenSuccessfulRetryOnTheSameOrder() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        sendWebhook("""
                {"event":"payment.failed","payload":{"payment":{"entity":{"id":"pay_fake_declined","order_id":"%s","error_description":"Card declined"}}}}
                """.formatted(order.getGatewayOrderId()), "evt_" + SEQ.incrementAndGet());
        assertEquals(PaymentStatus.FAILED, payment(order).getStatus());

        OrderResponse retry = paymentService.createOrder(order(booking));
        assertEquals(order.getPaymentRef(), retry.getPaymentRef());
        assertEquals(order.getGatewayOrderId(), retry.getGatewayOrderId());
        verify(gateway, times(1)).createOrder(anyLong(), anyString(), eq(booking));

        paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.getGatewayOrderId())));

        assertEquals(PaymentStatus.CAPTURED, payment(order).getStatus());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE booking_ref = ?", Integer.class, booking));
        assertEquals(1, published(booking, "PAYMENT_CAPTURED").size());
    }

    @Test
    void brokerDownIsRetriedWithBackoffThenPublished() {
        String booking = bookingRef();
        when(kafka.send(eq(TOPIC), eq(booking), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new KafkaException("broker unavailable")))
                .thenReturn(CompletableFuture.completedFuture(null));
        OrderResponse order = paymentService.createOrder(order(booking));

        var result = paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.getGatewayOrderId())));

        assertEquals(PaymentStatus.CAPTURED, result.getStatus(), "money is captured even though Kafka is down");
        OutboxEvent pending = event(order, OutboxEventType.PAYMENT_CAPTURED);
        assertEquals(OutboxStatus.PENDING, pending.getStatus());
        assertEquals(1, pending.getAttempts());
        assertTrue(pending.getNextAttemptAt().isAfter(Instant.now()), "backoff scheduled");
        assertTrue(pending.getLastError().startsWith("PAYMENT_EVENT_PUBLISH_FAILED"));

        makeDue(pending.getId());
        relay.runOnce();

        assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.PAYMENT_CAPTURED).getStatus());
        verify(kafka, times(2)).send(eq(TOPIC), eq(booking), anyString());
    }

    @Test
    void bookingRejectsThePaymentSoItIsRefundedExactlyOnce() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.getGatewayOrderId());
        paymentService.verify(verifyRequest(checkout));

        listener.onBookingEvent(bookingEvent("PAYMENT_REJECTED", booking, order.getPaymentRef()));

        Payment refunded = payment(order);
        assertEquals(PaymentStatus.REFUNDED, refunded.getStatus());
        assertEquals(BookingOutcome.REJECTED, refunded.getBookingOutcome());
        assertNotNull(refunded.getRefundId());
        verify(gateway, times(1)).refund(checkout.getRazorpayPaymentId(), 975000L, order.getPaymentRef());
        List<JsonNode> events = published(booking, "PAYMENT_REFUNDED");
        assertEquals(1, events.size());
        assertEquals("PAYMENT_REFUNDED:" + order.getPaymentRef(), events.get(0).path("eventId").asString());
        assertEquals(refunded.getRefundId(), events.get(0).path("refundId").asString());
        assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.PAYMENT_REFUNDED).getStatus());

        RefundRequest again = new RefundRequest();
        again.setBookingRef(booking);
        again.setPaymentRef(order.getPaymentRef());
        paymentService.requestRefund(again);
        verify(gateway, times(1)).refund(anyString(), anyLong(), anyString());
    }

    @Test
    void redeliveredPaymentRejectedRefundsOnlyOnce() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.getGatewayOrderId())));
        String rejected = bookingEvent("PAYMENT_REJECTED", booking, order.getPaymentRef());

        listener.onBookingEvent(rejected);
        listener.onBookingEvent(rejected);

        assertEquals(PaymentStatus.REFUNDED, payment(order).getStatus());
        verify(gateway, times(1)).refund(anyString(), anyLong(), anyString());
        assertEquals(1, published(booking, "PAYMENT_REFUNDED").size());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM payment_outbox WHERE payment_id = ?", Integer.class, payment(order).getId()));
    }

    @Test
    void refundCompletedLaterByWebhookPublishesPaymentRefundedOnce() {
        String booking = bookingRef();
        String refundId = "rfnd_pending_" + SEQ.incrementAndGet();
        doReturn(new PaymentGateway.GatewayRefund(refundId, false)).when(gateway).refund(anyString(), anyLong(), anyString());
        OrderResponse order = paymentService.createOrder(order(booking));
        FakeGateway.CheckoutResult checkout = fakeGateway.simulateCheckout(order.getGatewayOrderId());
        paymentService.verify(verifyRequest(checkout));
        listener.onBookingEvent(bookingEvent("PAYMENT_REJECTED", booking, order.getPaymentRef()));
        assertEquals(PaymentStatus.REFUND_PENDING, payment(order).getStatus());
        assertTrue(published(booking, "PAYMENT_REFUNDED").isEmpty());

        String processed = """
                {"event":"refund.processed","payload":{"refund":{"entity":{"id":"%s","payment_id":"%s"}}}}
                """.formatted(refundId, checkout.getRazorpayPaymentId());
        sendWebhook(processed, "evt_" + SEQ.incrementAndGet());
        sendWebhook(processed, "evt_" + SEQ.incrementAndGet());

        assertEquals(PaymentStatus.REFUNDED, payment(order).getStatus());
        List<JsonNode> events = published(booking, "PAYMENT_REFUNDED");
        assertEquals(1, events.size());
        assertEquals(refundId, events.get(0).path("refundId").asString());
    }

    @Test
    void unrelatedOrMismatchedBookingEventsAreIgnored() {
        String booking = bookingRef();
        OrderResponse order = paymentService.createOrder(order(booking));
        paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.getGatewayOrderId())));

        listener.onBookingEvent(bookingEvent("BOOKING_CANCELLED", booking, order.getPaymentRef()));
        listener.onBookingEvent(bookingEvent("PAYMENT_REJECTED", "AQWRONG1", order.getPaymentRef()));
        listener.onBookingEvent(bookingEvent("BOOKING_CONFIRMED", booking, "PAYNOSUCHPAYMNT"));

        assertEquals(PaymentStatus.CAPTURED, payment(order).getStatus());
        assertEquals(BookingOutcome.PENDING, payment(order).getBookingOutcome());
        verify(gateway, never()).refund(anyString(), anyLong(), anyString());
        assertThrows(JacksonException.class, () -> listener.onBookingEvent("{not json"));
    }

    @Test
    void manyRelayInstancesDeliverEachEventExactlyOnce() throws Exception {
        List<OrderResponse> orders = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String booking = bookingRef();
            when(kafka.send(eq(TOPIC), eq(booking), anyString())).thenReturn(CompletableFuture.failedFuture(new KafkaException("DOWN")));
            OrderResponse order = paymentService.createOrder(order(booking));
            paymentService.verify(verifyRequest(fakeGateway.simulateCheckout(order.getGatewayOrderId())));
            makeDue(event(order, OutboxEventType.PAYMENT_CAPTURED).getId());
            orders.add(order);
        }
        Map<String, AtomicInteger> deliveries = new ConcurrentHashMap<>();
        doAnswer(call -> {
            deliveries.computeIfAbsent(call.getArgument(1), ref -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(50);
            return CompletableFuture.completedFuture(null);
        }).when(kafka).send(anyString(), anyString(), anyString());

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
            assertEquals(1, deliveries.get(order.getBookingRef()).get(), "event for " + order.getBookingRef() + " delivered once");
            assertEquals(OutboxStatus.DONE, event(order, OutboxEventType.PAYMENT_CAPTURED).getStatus());
        }
    }

    private static String bookingRef() {
        return "AQ" + String.format("%06d", SEQ.incrementAndGet() % 1_000_000);
    }

    private static CreateOrderRequest order(String bookingRef) {
        CreateOrderRequest request = new CreateOrderRequest();
        request.setBookingRef(bookingRef);
        return request;
    }

    private static VerifyPaymentRequest verifyRequest(FakeGateway.CheckoutResult checkout) {
        return verifyRequest(checkout.getRazorpayOrderId(), checkout.getRazorpayPaymentId(), checkout.getRazorpaySignature());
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

    private static String bookingEvent(String type, String bookingRef, String paymentRef) {
        return """
                {"eventId":"%s:%s","eventType":"%s","occurredAt":"2026-12-13T14:58:08Z","bookingRef":"%s","paymentRef":"%s",
                 "refundRequired":true,"passengerCount":2,"futureField":{"nested":1}}
                """.formatted(type, paymentRef, type, bookingRef, paymentRef);
    }

    private List<JsonNode> published(String bookingRef, String eventType) {
        ArgumentCaptor<String> values = ArgumentCaptor.forClass(String.class);
        verify(kafka, atLeast(0)).send(eq(TOPIC), eq(bookingRef), values.capture());
        return values.getAllValues().stream().map(JSON::readTree)
                .filter(event -> eventType.equals(event.path("eventType").asString())).toList();
    }

    private boolean sendWebhook(String json, String eventId) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return webhookService.handle(body, HmacSigner.hmacSha256Hex(FakeGateway.WEBHOOK_SECRET, body), eventId);
    }

    private Payment payment(OrderResponse order) {
        return payments.findByPaymentRef(order.getPaymentRef()).orElseThrow();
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
