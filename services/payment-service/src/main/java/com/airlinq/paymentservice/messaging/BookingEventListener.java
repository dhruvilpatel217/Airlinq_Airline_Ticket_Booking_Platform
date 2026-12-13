package com.airlinq.paymentservice.messaging;

import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.messaging.event.BookingEvent;
import com.airlinq.paymentservice.outbox.OutboxRelay;
import com.airlinq.paymentservice.repository.PaymentRepository;
import com.airlinq.paymentservice.service.PaymentStateStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;

@Component
public class BookingEventListener {
    private static final Logger log = LoggerFactory.getLogger(BookingEventListener.class);

    private final JsonMapper json;
    private final PaymentRepository payments;
    private final PaymentStateStore stateStore;
    private final OutboxRelay relay;

    public BookingEventListener(JsonMapper json, PaymentRepository payments, PaymentStateStore stateStore, OutboxRelay relay) {
        this.json = json;
        this.payments = payments;
        this.stateStore = stateStore;
        this.relay = relay;
    }

    @KafkaListener(topics = "${kafka.topics.booking-events}", groupId = "payment-service")
    public void onBookingEvent(String message) {
        BookingEvent event = json.readValue(message, BookingEvent.class);
        String type = event.getEventType() == null ? "" : event.getEventType();
        switch (type) {
            case "BOOKING_CONFIRMED" -> findPayment(event)
                    .ifPresent(payment -> stateStore.setBookingOutcome(payment.getId(), BookingOutcome.CONFIRMED));
            case "PAYMENT_REJECTED" -> findPayment(event).ifPresent(this::reject);
            default -> log.debug("Ignoring booking event {} ({})", event.getEventId(), type);
        }
    }

    private void reject(Payment payment) {
        stateStore.rejectAndEnqueueRefund(payment.getId());
        relay.deliverNow(payment.getId(), OutboxEventType.REFUND_PAYMENT);
    }

    private Optional<Payment> findPayment(BookingEvent event) {
        if (event.getPaymentRef() == null) {
            log.warn("Booking event {} ({}) has no paymentRef; ignoring", event.getEventId(), event.getEventType());
            return Optional.empty();
        }
        Optional<Payment> payment = payments.findByPaymentRef(event.getPaymentRef())
                .filter(found -> found.getBookingRef().equals(event.getBookingRef()));
        if (payment.isEmpty()) {
            log.warn("Booking event {} ({}) for unknown payment {} / booking {}; ignoring", event.getEventId(),
                    event.getEventType(), event.getPaymentRef(), event.getBookingRef());
        }
        return payment;
    }
}
