package com.airlinq.bookingservice.event;

import com.airlinq.bookingservice.dto.request.ConfirmBookingRequest;
import com.airlinq.bookingservice.exception.RefundRequiredException;
import com.airlinq.bookingservice.outbox.BookingOutbox;
import com.airlinq.bookingservice.service.BookingConfirmationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentEventListener {
    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    private final BookingConfirmationService confirmationService;
    private final BookingOutbox outbox;
    private final JsonMapper jsonMapper;

    public PaymentEventListener(BookingConfirmationService confirmationService, BookingOutbox outbox, JsonMapper jsonMapper) {
        this.confirmationService = confirmationService;
        this.outbox = outbox;
        this.jsonMapper = jsonMapper;
    }

    @KafkaListener(topics = "${kafka.topics.payment-events}", groupId = "booking-service")
    public void onPaymentEvent(String message) {
        PaymentEvent event = jsonMapper.readValue(message, PaymentEvent.class);
        if (!PaymentEvent.PAYMENT_CAPTURED.equals(event.getEventType())) return;
        if (event.getBookingRef() == null || event.getPaymentRef() == null || event.getAmount() == null) {
            throw new IllegalArgumentException("INVALID_PAYMENT_EVENT");
        }

        ConfirmBookingRequest request = new ConfirmBookingRequest();
        request.setPaymentId(event.getPaymentRef());
        request.setAmount(event.getAmount());
        try {
            confirmationService.confirm(event.getBookingRef(), request);
        } catch (RefundRequiredException rejected) {
            log.warn("Payment {} rejected for booking {}: {}", event.getPaymentRef(), event.getBookingRef(), rejected.getMessage());
            outbox.recordRejection(event.getBookingRef(), event.getPaymentRef(), rejected.getMessage());
        }
    }
}
