package com.airlinq.bookingservice;

import com.airlinq.bookingservice.client.FlightClient;
import com.airlinq.bookingservice.client.PaymentClient;
import com.airlinq.bookingservice.client.PricingClient;
import com.airlinq.bookingservice.client.SeatClient;
import com.airlinq.bookingservice.client.dto.FlightInstanceResponse;
import com.airlinq.bookingservice.client.dto.QuoteResponse;
import com.airlinq.bookingservice.client.dto.SeatCommands;
import com.airlinq.bookingservice.client.dto.SeatInstanceResponse;
import com.airlinq.bookingservice.dto.request.ConfirmBookingRequest;
import com.airlinq.bookingservice.dto.request.CreateBookingRequest;
import com.airlinq.bookingservice.entity.Booking;
import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.Gender;
import com.airlinq.bookingservice.enums.PassengerType;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import com.airlinq.bookingservice.event.BookingEvent;
import com.airlinq.bookingservice.event.PaymentEventListener;
import com.airlinq.bookingservice.exception.DownstreamConflictException;
import com.airlinq.bookingservice.exception.IdempotencyKeyMismatchException;
import com.airlinq.bookingservice.exception.RefundRequiredException;
import com.airlinq.bookingservice.exception.RemoteServiceException;
import com.airlinq.bookingservice.exception.ResourceNotFoundException;
import com.airlinq.bookingservice.outbox.OutboxRelay;
import com.airlinq.bookingservice.repository.BookingRepository;
import com.airlinq.bookingservice.scheduler.BookingMaintenanceJobs;
import com.airlinq.bookingservice.service.BookingConfirmationService;
import com.airlinq.bookingservice.service.BookingService;
import com.airlinq.bookingservice.util.CurrentUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "booking.jobs.interval=1h",
        "booking.outbox.enabled=false",
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.auto-create=false",
        "booking.outbox.batch-size=1000",
        "spring.datasource.url=jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/airlinq_booking_test_db?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=30",
        "logging.level.org.hibernate.SQL=off"
})
class BookingSagaTest {
    private static final long USER = 42L;
    private static final long FLIGHT = 500L;
    private static final BigDecimal TOTAL = new BigDecimal("9750.00");

    @MockitoBean private PricingClient pricingClient;
    @MockitoBean private FlightClient flightClient;
    @MockitoBean private SeatClient seatClient;
    @MockitoBean private PaymentClient paymentClient;
    @MockitoBean private CurrentUser currentUser;
    @MockitoBean private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired private BookingService bookingService;
    @Autowired private BookingConfirmationService confirmationService;
    @Autowired private BookingMaintenanceJobs jobs;
    @Autowired private BookingRepository repository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentEventListener paymentListener;
    @Autowired private OutboxRelay outboxRelay;
    @Autowired private JsonMapper jsonMapper;

    private String quoteId;

    @BeforeEach
    void stubHappyPath() {
        quoteId = UUID.randomUUID().toString();
        when(currentUser.requireId()).thenReturn(USER);
        when(currentUser.isAdmin()).thenReturn(false);

        QuoteResponse quote = new QuoteResponse();
        quote.setQuoteId(quoteId);
        quote.setFareId(10L);
        quote.setFlightInstanceId(FLIGHT);
        quote.setFlightNumber("AQ101");
        quote.setCabinClass("ECONOMY");
        quote.setFareType("SAVER");
        quote.setCurrency("INR");
        quote.setPassengerCount(2);
        quote.setTotalAmount(TOTAL);
        quote.setExpiresAt(Instant.now().plus(Duration.ofMinutes(15)));
        when(pricingClient.getQuote(anyString())).thenReturn(quote);

        FlightInstanceResponse flight = new FlightInstanceResponse();
        flight.setId(FLIGHT);
        flight.setFlightNumber("AQ101");
        flight.setAirlineId(7L);
        flight.setDepartureUtc(Instant.now().plus(Duration.ofDays(30)));
        flight.setStatus("SCHEDULED");
        when(flightClient.getFlightInstanceById(FLIGHT)).thenReturn(flight);

        when(seatClient.getSeats(eq(FLIGHT), eq("ECONOMY"))).thenReturn(List.of(
                new SeatInstanceResponse(101L, FLIGHT, "12A", "ECONOMY", "AVAILABLE"),
                new SeatInstanceResponse(102L, FLIGHT, "12B", "ECONOMY", "AVAILABLE")));
        when(seatClient.hold(any())).thenAnswer(call -> {
            SeatCommands.Hold hold = call.getArgument(0);
            return new SeatCommands.HoldResult(hold.getHoldRef(), FLIGHT, Instant.now().plus(Duration.ofMinutes(10)));
        });
        when(seatClient.confirm(any())).thenAnswer(call -> new SeatCommands.OperationResult(
                call.<SeatCommands.Confirm>getArgument(0).getHoldRef(), "CONFIRM", 2));
        when(seatClient.release(any())).thenReturn(new SeatCommands.OperationResult("x", "RELEASE", 2));
        when(seatClient.cancel(any())).thenReturn(new SeatCommands.OperationResult("x", "CANCEL", 2));
        when(kafkaTemplate.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    void createHoldsSeatsAndWaitsForPayment() {
        BookingService.CreateResult result = bookingService.create(key(), request());

        assertTrue(result.isCreated());
        assertEquals(BookingStatus.PAYMENT_PENDING, result.getBooking().getStatus());
        assertEquals(TOTAL, result.getBooking().getTotalAmount());
        assertNotNull(result.getBooking().getExpiresAt());
        assertEquals(List.of(PassengerType.ADULT, PassengerType.CHILD),
                result.getBooking().getPassengers().stream().map(p -> p.getPassengerType()).toList());
        verify(seatClient).hold(argThat(hold -> hold.getHoldRef().equals(result.getBooking().getBookingRef())
                && hold.getUserId() == USER && hold.getSeatInstanceIds().equals(List.of(101L, 102L))));
    }

    @Test
    void retryWithSameKeyReturnsSameBookingAndHoldsOnce() {
        String key = key();
        BookingService.CreateResult first = bookingService.create(key, request());
        BookingService.CreateResult retry = bookingService.create(key, request());

        assertFalse(retry.isCreated());
        assertEquals(first.getBooking().getBookingRef(), retry.getBooking().getBookingRef());
        verify(seatClient, times(1)).hold(any());
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() {
        String key = key();
        bookingService.create(key, request());
        CreateBookingRequest changed = request();
        changed.setContactEmail("someone.else@example.com");

        assertThrows(IdempotencyKeyMismatchException.class, () -> bookingService.create(key, changed));
    }

    @Test
    void twentyConcurrentDuplicateSubmissionsCreateExactlyOneBooking() throws Exception {
        String key = key();
        Set<String> refs = ConcurrentHashMap.newKeySet();
        AtomicInteger created = new AtomicInteger();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());

        race(20, i -> {
            try {
                BookingService.CreateResult result = bookingService.create(key, request());
                refs.add(result.getBooking().getBookingRef());
                if (result.isCreated()) created.incrementAndGet();
            } catch (Throwable unexpected) {
                errors.add(unexpected);
            }
        });

        assertTrue(errors.isEmpty(), "unexpected: " + errors);
        assertEquals(1, refs.size(), "all 20 callers must get the same booking");
        assertEquals(1, created.get(), "only one call may create it");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE idempotency_key = ?", Integer.class, key));
        verify(seatClient, times(1)).hold(any());
    }

    @Test
    void seatsTakenAtHoldTimeFailsBookingWithoutCompensation() {
        doThrow(new DownstreamConflictException("SEATS_UNAVAILABLE", Map.of("101", "12A:HELD"))).when(seatClient).hold(any());
        String key = key();

        assertThrows(DownstreamConflictException.class, () -> bookingService.create(key, request()));

        Booking booking = byKey(key);
        assertEquals(BookingStatus.FAILED, booking.getStatus());
        assertEquals("SEATS_UNAVAILABLE", booking.getFailureReason());
        verify(seatClient, never()).release(any());
    }

    @Test
    void seatServiceTimeoutCompensatesWithReleaseAndRetriesUntilItWorks() {
        doThrow(new RuntimeException("read timed out")).when(seatClient).hold(any());
        doThrow(new RuntimeException("seat-service down"))
                .doReturn(new SeatCommands.OperationResult("x", "RELEASE", 2))
                .when(seatClient).release(any());
        String key = key();

        assertThrows(RemoteServiceException.class, () -> bookingService.create(key, request()));
        Booking failed = byKey(key);
        assertEquals(BookingStatus.FAILED, failed.getStatus());
        assertEquals(SeatSyncAction.RELEASE, failed.getSeatSyncAction(), "intent to release must survive the failure");

        jobs.retrySeatSync();

        assertEquals(SeatSyncAction.NONE, byKey(key).getSeatSyncAction());
        verify(seatClient, times(2)).release(argThat(release -> release.getHoldRef().equals(failed.getBookingRef())));
    }

    @Test
    void paymentConfirmsBookingAndRetriesAreIdempotent() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();

        assertEquals(BookingStatus.CONFIRMED, confirmationService.confirm(ref, payment("pay_1", TOTAL)).getStatus());
        assertEquals(BookingStatus.CONFIRMED, confirmationService.confirm(ref, payment("pay_1", TOTAL)).getStatus());
        RefundRequiredException secondPayment = assertThrows(RefundRequiredException.class,
                () -> confirmationService.confirm(ref, payment("pay_2", TOTAL)));
        assertEquals("ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT", secondPayment.getMessage());
        assertEquals("pay_1", repository.findWithPassengersByBookingRef(ref).orElseThrow().getPaymentId());
    }

    @Test
    void wrongAmountIsNeverConfirmed() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();

        assertThrows(RefundRequiredException.class, () -> confirmationService.confirm(ref, payment("pay_1", new BigDecimal("1.00"))));
        assertEquals(BookingStatus.PAYMENT_PENDING, repository.findWithPassengersByBookingRef(ref).orElseThrow().getStatus());
        verify(seatClient, never()).confirm(any());
    }

    @Test
    void latePaymentAfterExpiryReHoldsFreeSeatsAndConfirms() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        expireNow(ref);
        assertEquals(1, jobs.expireOverdue());
        assertEquals(BookingStatus.EXPIRED, repository.findWithPassengersByBookingRef(ref).orElseThrow().getStatus());

        doThrow(new DownstreamConflictException("HOLD_LOST", Map.of()))
                .doReturn(new SeatCommands.OperationResult(ref, "CONFIRM", 2))
                .when(seatClient).confirm(any());

        assertEquals(BookingStatus.CONFIRMED, confirmationService.confirm(ref, payment("pay_late", TOTAL)).getStatus());
        verify(seatClient, times(2)).hold(argThat(hold -> hold.getHoldRef().equals(ref)));
    }

    @Test
    void latePaymentWhenSeatsAreGoneFailsAndRequiresRefund() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        expireNow(ref);
        jobs.expireOverdue();
        doThrow(new DownstreamConflictException("HOLD_LOST", Map.of())).when(seatClient).confirm(any());
        doThrow(new DownstreamConflictException("SEATS_UNAVAILABLE", Map.of())).when(seatClient).hold(any());

        RefundRequiredException refund = assertThrows(RefundRequiredException.class,
                () -> confirmationService.confirm(ref, payment("pay_late", TOTAL)));

        assertEquals("SEATS_LOST_AFTER_PAYMENT", refund.getMessage());
        Booking booking = repository.findWithPassengersByBookingRef(ref).orElseThrow();
        assertEquals(BookingStatus.FAILED, booking.getStatus());
        assertTrue(booking.isRefundRequired());
    }

    @Test
    void cancellingConfirmedBookingFreesSeatsAndFlagsRefund() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        confirmationService.confirm(ref, payment("pay_1", TOTAL));

        var cancelled = bookingService.cancel(ref);

        assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
        assertTrue(cancelled.isRefundRequired());
        verify(seatClient).cancel(argThat(cancel -> cancel.getHoldRef().equals(ref)));
        verify(paymentClient).requestRefund(argThat(refund -> refund.getBookingRef().equals(ref) && refund.getPaymentRef().equals("pay_1")));
        assertNotNull(repository.findWithPassengersByBookingRef(ref).orElseThrow().getRefundRequestedAt());
        assertEquals(BookingStatus.CANCELLED, bookingService.cancel(ref).getStatus());
        verify(paymentClient, times(1)).requestRefund(any());
    }

    @Test
    void refundRequestFailingDuringCancelIsRetriedByTheJob() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        confirmationService.confirm(ref, payment("pay_9", TOTAL));
        doThrow(new RuntimeException("payment-service down")).doNothing().when(paymentClient).requestRefund(any());

        bookingService.cancel(ref);
        assertNull(repository.findWithPassengersByBookingRef(ref).orElseThrow().getRefundRequestedAt(), "refund still owed");

        assertTrue(jobs.requestPendingRefunds() >= 1);

        assertNotNull(repository.findWithPassengersByBookingRef(ref).orElseThrow().getRefundRequestedAt());
        verify(paymentClient, times(2)).requestRefund(argThat(refund -> refund.getPaymentRef().equals("pay_9")));
    }

    @Test
    void paymentForAlreadyCancelledBookingIsRejectedWithoutTouchingSeats() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        bookingService.cancel(ref);

        RefundRequiredException refund = assertThrows(RefundRequiredException.class,
                () -> confirmationService.confirm(ref, payment("pay_1", TOTAL)));

        assertEquals("BOOKING_NOT_CONFIRMABLE_CANCELLED", refund.getMessage());
        verify(seatClient, never()).confirm(any());
    }

    @Test
    void userCancelLandingWhilePaymentConfirmIsInFlightGivesSeatsBackAndRequiresRefund() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        doAnswer(call -> {
            bookingService.cancel(ref);
            return new SeatCommands.OperationResult(ref, "CONFIRM", 2);
        }).when(seatClient).confirm(any());

        RefundRequiredException refund = assertThrows(RefundRequiredException.class,
                () -> confirmationService.confirm(ref, payment("pay_1", TOTAL)));

        assertEquals("BOOKING_NOT_CONFIRMABLE_CANCELLED", refund.getMessage());
        verify(seatClient).cancel(argThat(cancel -> cancel.getHoldRef().equals(ref)));
        Booking booking = repository.findWithPassengersByBookingRef(ref).orElseThrow();
        assertEquals(BookingStatus.CANCELLED, booking.getStatus());
        assertTrue(booking.isRefundRequired());
        assertEquals(SeatSyncAction.NONE, booking.getSeatSyncAction());
    }

    @Test
    void bookingStuckInInitiatedIsFailedAndItsSeatsReleased() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        jdbc.update("UPDATE bookings SET status='INITIATED', created_at=? WHERE booking_ref=?",
                Timestamp.from(Instant.now().minus(Duration.ofMinutes(10))), ref);

        assertTrue(jobs.failStaleInitiated() >= 1);

        Booking booking = repository.findWithPassengersByBookingRef(ref).orElseThrow();
        assertEquals(BookingStatus.FAILED, booking.getStatus());
        assertEquals("ABANDONED", booking.getFailureReason());
        verify(seatClient).release(argThat(release -> release.getHoldRef().equals(ref)));
    }

    @Test
    void everyTransitionWritesExactlyOneMatchingOutboxEvent() {
        String confirmed = bookingService.create(key(), request()).getBooking().getBookingRef();
        confirmationService.confirm(confirmed, payment("pay_1", TOTAL));
        String cancelled = bookingService.create(key(), request()).getBooking().getBookingRef();
        bookingService.cancel(cancelled);
        String expired = bookingService.create(key(), request()).getBooking().getBookingRef();
        expireNow(expired);
        jobs.expireOverdue();
        doThrow(new DownstreamConflictException("SEATS_UNAVAILABLE", Map.of())).when(seatClient).hold(any());
        String failedKey = key();
        assertThrows(DownstreamConflictException.class, () -> bookingService.create(failedKey, request()));
        String failed = byKey(failedKey).getBookingRef();

        assertEquals(List.of("BOOKING_CONFIRMED"), types(confirmed));
        assertEquals(List.of("BOOKING_CANCELLED"), types(cancelled));
        assertEquals(List.of("BOOKING_EXPIRED"), types(expired));
        assertEquals(List.of("BOOKING_FAILED"), types(failed));
        assertEquals("SEATS_UNAVAILABLE", events(failed).get(0).getReason());
        BookingEvent event = events(confirmed).get(0);
        assertEquals("pay_1", event.getPaymentRef());
        assertEquals(Long.valueOf(USER), event.getUserId());
        assertEquals(TOTAL, event.getTotalAmount());
        assertEquals("asha@example.com", event.getContactEmail());
        assertEquals(Integer.valueOf(2), event.getPassengerCount());
        assertFalse(event.getRefundRequired());
        assertNotNull(UUID.fromString(event.getEventId()));
        assertTrue(payloads(confirmed).get(0).contains("\"occurredAt\":\"20"));
    }

    @Test
    void paymentCapturedEventConfirmsBookingOnceEvenWhenDeliveredTwice() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();

        paymentListener.onPaymentEvent(captured(ref, "pay_1", TOTAL));
        paymentListener.onPaymentEvent(captured(ref, "pay_1", TOTAL));

        assertEquals(BookingStatus.CONFIRMED, repository.findWithPassengersByBookingRef(ref).orElseThrow().getStatus());
        assertEquals(List.of("BOOKING_CONFIRMED"), types(ref));
        assertEquals("pay_1", events(ref).get(0).getPaymentRef());
    }

    @Test
    void capturedPaymentForCancelledBookingIsRejectedOnceEvenWhenDeliveredTwice() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        bookingService.cancel(ref);

        paymentListener.onPaymentEvent(captured(ref, "pay_1", TOTAL));
        paymentListener.onPaymentEvent(captured(ref, "pay_1", TOTAL));

        assertEquals(List.of("BOOKING_CANCELLED", "PAYMENT_REJECTED"), types(ref));
        BookingEvent rejection = events(ref).get(1);
        assertEquals("PAYMENT_REJECTED:pay_1", rejection.getEventId());
        assertEquals("pay_1", rejection.getPaymentRef());
        assertEquals("BOOKING_NOT_CONFIRMABLE_CANCELLED", rejection.getReason());
        assertTrue(rejection.getRefundRequired());
        assertEquals(Long.valueOf(USER), rejection.getUserId());
    }

    @Test
    void secondCapturedPaymentForAConfirmedBookingIsRejectedForRefund() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();

        paymentListener.onPaymentEvent(captured(ref, "pay_1", TOTAL));
        paymentListener.onPaymentEvent(captured(ref, "pay_2", TOTAL));
        paymentListener.onPaymentEvent(captured(ref, "pay_2", TOTAL));

        assertEquals(List.of("BOOKING_CONFIRMED", "PAYMENT_REJECTED"), types(ref));
        BookingEvent rejection = events(ref).get(1);
        assertEquals("PAYMENT_REJECTED:pay_2", rejection.getEventId());
        assertEquals("ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT", rejection.getReason());
        assertEquals("pay_1", repository.findWithPassengersByBookingRef(ref).orElseThrow().getPaymentId());
    }

    @Test
    void otherPaymentEventsAreIgnoredAndUnknownBookingsAreNotRetried() {
        paymentListener.onPaymentEvent("{\"eventType\":\"PAYMENT_REFUNDED\",\"bookingRef\":\"AQNOPE00\",\"paymentRef\":\"pay_1\",\"newField\":1}");

        assertThrows(ResourceNotFoundException.class, () -> paymentListener.onPaymentEvent(captured("AQNOPE00", "pay_1", TOTAL)));
        assertThrows(JacksonException.class, () -> paymentListener.onPaymentEvent("not json"));
        verify(seatClient, never()).confirm(any());
    }

    @Test
    void relayPublishesPendingEventsKeyedByBookingRefAndMarksThemSent() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        bookingService.cancel(ref);

        outboxRelay.runOnce();

        verify(kafkaTemplate).send(eq("booking-events"), eq(ref), argThat(payload -> payload.contains("BOOKING_CANCELLED")));
        Map<String, Object> row = outboxRow(ref);
        assertEquals("SENT", row.get("status"));
        assertEquals(1, ((Number) row.get("attempts")).intValue());
    }

    @Test
    void brokerFailureReschedulesEventInsteadOfMarkingItSent() {
        String ref = bookingService.create(key(), request()).getBooking().getBookingRef();
        bookingService.cancel(ref);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        outboxRelay.runOnce();

        verify(kafkaTemplate).send(eq("booking-events"), eq(ref), anyString());
        Map<String, Object> row = outboxRow(ref);
        assertEquals("PENDING", row.get("status"));
        assertEquals(1, ((Number) row.get("attempts")).intValue());
        assertTrue(((String) row.get("last_error")).contains("broker down"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM booking_outbox WHERE booking_ref=? AND next_attempt_at > created_at",
                Integer.class, ref));
    }

    private CreateBookingRequest request() {
        CreateBookingRequest request = new CreateBookingRequest();
        request.setQuoteId(quoteId);
        request.setContactEmail("asha@example.com");
        request.setContactPhone("+919800000000");
        request.setPassengers(List.of(
                passenger("Asha", "Rao", LocalDate.of(1990, 4, 2), Gender.FEMALE, 101L),
                passenger("Kiran", "Rao", LocalDate.of(2018, 9, 9), Gender.MALE, 102L)));
        return request;
    }

    private static CreateBookingRequest.Passenger passenger(String first, String last, LocalDate dob, Gender gender, long seat) {
        CreateBookingRequest.Passenger passenger = new CreateBookingRequest.Passenger();
        passenger.setFirstName(first);
        passenger.setLastName(last);
        passenger.setDateOfBirth(dob);
        passenger.setGender(gender);
        passenger.setSeatInstanceId(seat);
        return passenger;
    }

    private static ConfirmBookingRequest payment(String paymentId, BigDecimal amount) {
        ConfirmBookingRequest request = new ConfirmBookingRequest();
        request.setPaymentId(paymentId);
        request.setAmount(amount);
        return request;
    }

    private static String captured(String ref, String paymentRef, BigDecimal amount) {
        return "{\"eventId\":\"PAYMENT_CAPTURED:" + paymentRef + "\",\"eventType\":\"PAYMENT_CAPTURED\",\"occurredAt\":\"2026-12-13T14:58:07Z\","
                + "\"bookingRef\":\"" + ref + "\",\"paymentRef\":\"" + paymentRef + "\",\"userId\":42,\"amount\":" + amount + ",\"currency\":\"INR\"}";
    }

    private List<String> types(String ref) {
        return jdbc.queryForList("SELECT event_type FROM booking_outbox WHERE booking_ref=? ORDER BY id", String.class, ref);
    }

    private List<String> payloads(String ref) {
        return jdbc.queryForList("SELECT payload FROM booking_outbox WHERE booking_ref=? ORDER BY id", String.class, ref);
    }

    private List<BookingEvent> events(String ref) {
        return payloads(ref).stream().map(payload -> jsonMapper.readValue(payload, BookingEvent.class)).toList();
    }

    private Map<String, Object> outboxRow(String ref) {
        return jdbc.queryForMap("SELECT * FROM booking_outbox WHERE booking_ref=?", ref);
    }

    private static String key() {
        return "key-" + UUID.randomUUID();
    }

    private Booking byKey(String key) {
        return repository.findWithPassengersByUserIdAndIdempotencyKey(USER, key).orElseThrow();
    }

    private void expireNow(String ref) {
        jdbc.update("UPDATE bookings SET expires_at=? WHERE booking_ref=?", Timestamp.from(Instant.now().minusSeconds(5)), ref);
    }

    private interface Task {
        void run(int index) throws Exception;
    }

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
                } finally {
                    done.countDown();
                }
            });
        }
        ready.await();
        start.countDown();
        assertTrue(done.await(120, TimeUnit.SECONDS));
        pool.shutdownNow();
    }
}
