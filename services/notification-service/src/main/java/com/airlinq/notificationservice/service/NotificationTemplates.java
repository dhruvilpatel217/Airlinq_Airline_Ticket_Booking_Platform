package com.airlinq.notificationservice.service;

import com.airlinq.notificationservice.entity.BookingContact;
import com.airlinq.notificationservice.event.BookingEvent;
import com.airlinq.notificationservice.event.PaymentEvent;

public final class NotificationTemplates {

    private NotificationTemplates() {
    }

    public static NotificationContent bookingConfirmed(BookingEvent event, BookingContact contact) {
        return new NotificationContent(
                String.format("Booking %s confirmed", event.getBookingRef()),
                String.format("Your booking %s is confirmed.%nFlight: %s%nDeparture (UTC): %s%nPassengers: %s%nTotal paid: %s %s",
                        event.getBookingRef(), value(contact.getFlightNumber()), value(contact.getDepartureUtc()),
                        value(event.getPassengerCount()), value(event.getCurrency()), value(event.getTotalAmount())));
    }

    public static NotificationContent bookingCancelled(BookingEvent event) {
        String refund = Boolean.TRUE.equals(event.getRefundRequired())
                ? " Your payment will be refunded to the original payment method." : "";
        return new NotificationContent(
                String.format("Booking %s cancelled", event.getBookingRef()),
                String.format("Your booking %s has been cancelled.%s", event.getBookingRef(), refund));
    }

    public static NotificationContent bookingExpired(BookingEvent event) {
        return new NotificationContent(
                String.format("Booking %s expired", event.getBookingRef()),
                String.format("Your booking %s has expired because the payment was not received in time. The held seats have been released.",
                        event.getBookingRef()));
    }

    public static NotificationContent bookingFailed(BookingEvent event) {
        return new NotificationContent(
                String.format("We could not confirm booking %s", event.getBookingRef()),
                String.format("We could not confirm booking %s, your payment will be refunded.", event.getBookingRef()));
    }

    public static NotificationContent paymentRefunded(PaymentEvent event) {
        return new NotificationContent(
                String.format("Refund of %s %s processed for booking %s", value(event.getCurrency()), value(event.getAmount()),
                        event.getBookingRef()),
                String.format("A refund of %s %s for booking %s has been processed.%nPayment: %s%nRefund reference: %s",
                        value(event.getCurrency()), value(event.getAmount()), event.getBookingRef(),
                        value(event.getPaymentRef()), value(event.getRefundId())));
    }

    private static Object value(Object value) {
        return value == null ? "-" : value;
    }
}
