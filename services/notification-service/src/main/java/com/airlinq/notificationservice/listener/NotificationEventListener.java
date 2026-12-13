package com.airlinq.notificationservice.listener;

import com.airlinq.notificationservice.event.BookingEvent;
import com.airlinq.notificationservice.event.PaymentEvent;
import com.airlinq.notificationservice.service.NotificationService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class NotificationEventListener {

    private final JsonMapper jsonMapper;
    private final NotificationService notificationService;

    public NotificationEventListener(JsonMapper jsonMapper, NotificationService notificationService) {
        this.jsonMapper = jsonMapper;
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = "${kafka.topics.booking-events}")
    public void onBookingEvent(String payload) {
        if (payload == null) return;
        notificationService.handleBookingEvent(jsonMapper.readValue(payload, BookingEvent.class));
    }

    @KafkaListener(topics = "${kafka.topics.payment-events}")
    public void onPaymentEvent(String payload) {
        if (payload == null) return;
        notificationService.handlePaymentEvent(jsonMapper.readValue(payload, PaymentEvent.class));
    }
}
