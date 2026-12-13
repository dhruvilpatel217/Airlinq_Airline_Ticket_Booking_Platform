package com.airlinq.notificationservice.service;

import com.airlinq.notificationservice.dto.response.NotificationResponse;
import com.airlinq.notificationservice.event.BookingEvent;
import com.airlinq.notificationservice.event.PaymentEvent;

import java.util.List;

public interface NotificationService {

    void handleBookingEvent(BookingEvent event);

    void handlePaymentEvent(PaymentEvent event);

    void handlePaymentEventWithFallbackRecipient(PaymentEvent event);

    List<NotificationResponse> getMyNotifications();
}
