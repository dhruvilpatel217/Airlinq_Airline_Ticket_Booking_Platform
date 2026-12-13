package com.airlinq.bookingservice.outbox;

import com.airlinq.bookingservice.entity.Booking;
import com.airlinq.bookingservice.entity.BookingOutboxEvent;
import com.airlinq.bookingservice.enums.BookingEventType;
import com.airlinq.bookingservice.event.BookingEvent;
import com.airlinq.bookingservice.exception.ResourceNotFoundException;
import com.airlinq.bookingservice.repository.BookingOutboxRepository;
import com.airlinq.bookingservice.repository.BookingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Component
public class BookingOutbox {
    private static final Logger log = LoggerFactory.getLogger(BookingOutbox.class);

    private final BookingOutboxRepository outbox;
    private final BookingRepository bookings;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public BookingOutbox(BookingOutboxRepository outbox, BookingRepository bookings, TransactionTemplate transactionTemplate,
                         JsonMapper jsonMapper, Clock clock) {
        this.outbox = outbox;
        this.bookings = bookings;
        this.transactionTemplate = transactionTemplate;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    public void append(Booking booking, BookingEventType type) {
        save(booking, type, UUID.randomUUID().toString(), booking.getPaymentId(), booking.isRefundRequired(),
                booking.getFailureReason());
    }

    public void recordRejection(String bookingRef, String paymentRef, String reason) {
        String eventId = BookingEventType.PAYMENT_REJECTED.name() + ":" + paymentRef;
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Booking booking = bookings.findWithPassengersByBookingRef(bookingRef)
                        .orElseThrow(() -> new ResourceNotFoundException("BOOKING_NOT_FOUND"));
                save(booking, BookingEventType.PAYMENT_REJECTED, eventId, paymentRef, true, reason);
            });
        } catch (DataIntegrityViolationException duplicate) {
            log.info("Rejection {} already recorded", eventId);
        }
    }

    private void save(Booking booking, BookingEventType type, String eventId, String paymentRef, boolean refundRequired,
                      String reason) {
        Instant now = clock.instant();
        BookingEvent event = BookingEvent.builder()
                .eventId(eventId)
                .eventType(type.name())
                .occurredAt(now)
                .bookingRef(booking.getBookingRef())
                .userId(booking.getUserId())
                .contactEmail(booking.getContactEmail())
                .flightNumber(booking.getFlightNumber())
                .departureUtc(booking.getDepartureUtc())
                .totalAmount(booking.getTotalAmount())
                .currency(booking.getCurrency())
                .passengerCount(booking.getPassengerCount())
                .paymentRef(paymentRef)
                .refundRequired(refundRequired)
                .reason(reason)
                .build();

        BookingOutboxEvent row = new BookingOutboxEvent();
        row.setEventId(eventId);
        row.setBookingId(booking.getId());
        row.setBookingRef(booking.getBookingRef());
        row.setEventType(type);
        row.setPayload(jsonMapper.writeValueAsString(event));
        row.setNextAttemptAt(now);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        outbox.saveAndFlush(row);
    }
}
