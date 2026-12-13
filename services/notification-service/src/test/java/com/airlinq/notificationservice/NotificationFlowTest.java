package com.airlinq.notificationservice;

import com.airlinq.notificationservice.entity.BookingContact;
import com.airlinq.notificationservice.entity.Notification;
import com.airlinq.notificationservice.enums.NotificationStatus;
import com.airlinq.notificationservice.enums.NotificationType;
import com.airlinq.notificationservice.event.PaymentEvent;
import com.airlinq.notificationservice.exception.RecipientNotYetKnownException;
import com.airlinq.notificationservice.listener.NotificationEventListener;
import com.airlinq.notificationservice.repository.BookingContactRepository;
import com.airlinq.notificationservice.repository.NotificationRepository;
import com.airlinq.notificationservice.sender.NotificationSender;
import com.airlinq.notificationservice.service.NotificationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.core.JacksonException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "DB_PASSWORD", matches = ".+")
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "spring.kafka.listener.auto-startup=false",
        "spring.datasource.url=jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/airlinq_notification_test_db?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "logging.level.org.hibernate.SQL=off"
})
class NotificationFlowTest {
    private static final long USER = 42L;
    private static final String EMAIL = "riya@example.com";

    @MockitoBean private NotificationSender sender;

    @Autowired private NotificationEventListener listener;
    @Autowired private NotificationRepository notifications;
    @Autowired private BookingContactRepository contacts;
    @Autowired private MockMvc mockMvc;
    @Autowired private NotificationService notificationService;
    @Autowired private ConsumerRecordRecoverer recoverer;

    @BeforeEach
    void clean() {
        notifications.deleteAll();
        contacts.deleteAll();
    }

    @Test
    void bookingConfirmedSendsOneNotificationAndStoresContact() {
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_CONFIRMED", "AQJBX3ZW", USER, false));

        List<Notification> all = notifications.findAll();
        assertEquals(1, all.size());
        Notification notification = all.get(0);
        assertEquals(NotificationType.BOOKING_CONFIRMED, notification.getType());
        assertEquals(NotificationStatus.SENT, notification.getStatus());
        assertEquals(EMAIL, notification.getRecipient());
        assertEquals("Booking AQJBX3ZW confirmed", notification.getSubject());
        assertTrue(notification.getBody().contains("AQ-101"));
        assertTrue(notification.getBody().contains("INR 11847.70"));
        assertNotNull(notification.getSentAt());

        BookingContact contact = contacts.findById("AQJBX3ZW").orElseThrow();
        assertEquals(USER, contact.getUserId());
        assertEquals(EMAIL, contact.getContactEmail());
        assertEquals("AQ-101", contact.getFlightNumber());
        verify(sender).send(eq(EMAIL), eq("Booking AQJBX3ZW confirmed"), anyString());
    }

    @Test
    void sameEventDeliveredTwiceSendsOnce() {
        String event = bookingEvent(UUID.randomUUID().toString(), "BOOKING_CONFIRMED", "AQJBX3ZW", USER, false);

        listener.onBookingEvent(event);
        listener.onBookingEvent(event);

        assertEquals(1, notifications.count());
        assertEquals(1, contacts.count());
        verify(sender, times(1)).send(anyString(), anyString(), anyString());
    }

    @Test
    void refundUsesEmailFromEarlierBookingEvent() {
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_CANCELLED", "AQJBX3ZW", USER, true));

        listener.onPaymentEvent("""
                {"eventId":"PAYMENT_REFUNDED:PAY1","eventType":"PAYMENT_REFUNDED","occurredAt":"2026-12-13T15:10:00Z",
                 "bookingRef":"AQJBX3ZW","paymentRef":"PAY1","userId":42,"amount":11847.70,"currency":"INR","refundId":"rfnd_1"}
                """);

        Notification refund = notifications.findByEventId("PAYMENT_REFUNDED:PAY1").orElseThrow();
        assertEquals(EMAIL, refund.getRecipient());
        assertEquals(USER, refund.getUserId());
        assertEquals("Refund of INR 11847.70 processed for booking AQJBX3ZW", refund.getSubject());
        assertEquals(NotificationStatus.SENT, refund.getStatus());
        assertEquals(2, notifications.count());
    }

    @Test
    void refundBeforeBookingEventIsRetriedUntilTheContactArrives() {
        String refund = """
                {"eventId":"PAYMENT_REFUNDED:PAY3","eventType":"PAYMENT_REFUNDED","bookingRef":"AQJBX3ZW","userId":42,"amount":11847.70,"currency":"INR"}
                """;

        assertThrows(RecipientNotYetKnownException.class, () -> listener.onPaymentEvent(refund));
        assertEquals(0, notifications.count());
        verifyNoInteractions(sender);

        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_CONFIRMED", "AQJBX3ZW", USER, false));
        listener.onPaymentEvent(refund);

        Notification notification = notifications.findByEventId("PAYMENT_REFUNDED:PAY3").orElseThrow();
        assertEquals(EMAIL, notification.getRecipient());
        assertEquals(NotificationStatus.SENT, notification.getStatus());
    }

    @Test
    void refundForUnknownBookingFallsBackToUserRecipientOnceRetriesAreExhausted() {
        String refund = """
                {"eventId":"PAYMENT_REFUNDED:PAY2","eventType":"PAYMENT_REFUNDED","bookingRef":"UNKNOWN1","userId":7,"amount":10.00,"currency":"INR"}
                """;
        RuntimeException exhausted = assertThrows(RecipientNotYetKnownException.class, () -> listener.onPaymentEvent(refund));
        ConsumerRecord<String, String> record = new ConsumerRecord<>("payment-events", 0, 0L, "UNKNOWN1", refund);

        recoverer.accept(record, new ListenerExecutionFailedException("Listener failed", exhausted));
        recoverer.accept(record, new ListenerExecutionFailedException("Listener failed", exhausted));

        Notification notification = notifications.findByEventId("PAYMENT_REFUNDED:PAY2").orElseThrow();
        assertEquals("user:7", notification.getRecipient());
        assertEquals(7L, notification.getUserId());
        assertEquals(NotificationStatus.SENT, notification.getStatus());
        assertEquals(1, notifications.count());
        verify(sender, times(1)).send(eq("user:7"), anyString(), anyString());

        listener.onPaymentEvent(refund);
        verify(sender, times(1)).send(anyString(), anyString(), anyString());
    }

    @Test
    void fallbackMethodSendsToUserRecipientAndIsIdempotent() {
        PaymentEvent refund = PaymentEvent.builder().eventId("PAYMENT_REFUNDED:PAY4").eventType("PAYMENT_REFUNDED")
                .bookingRef("UNKNOWN2").userId(9L).amount(new BigDecimal("50.00")).currency("INR").build();

        notificationService.handlePaymentEventWithFallbackRecipient(refund);
        notificationService.handlePaymentEventWithFallbackRecipient(refund);

        assertEquals("user:9", notifications.findByEventId("PAYMENT_REFUNDED:PAY4").orElseThrow().getRecipient());
        assertEquals(1, notifications.count());
        verify(sender, times(1)).send(eq("user:9"), eq("Refund of INR 50.00 processed for booking UNKNOWN2"), anyString());
    }

    @Test
    void bookingFailedNotifiesOnlyWhenRefundRequired() {
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_FAILED", "AQJBX3ZW", USER, false));
        assertEquals(0, notifications.count());
        assertEquals(1, contacts.count());

        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_FAILED", "AQJBX3ZW", USER, true));
        assertEquals(1, notifications.count());
        assertEquals("We could not confirm booking AQJBX3ZW", notifications.findAll().get(0).getSubject());
    }

    @Test
    void unknownAndUninterestingEventTypesAreIgnored() {
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_TELEPORTED", "AQJBX3ZW", USER, false));
        listener.onBookingEvent(bookingEvent("PAYMENT_REJECTED:PAY1", "PAYMENT_REJECTED", "AQJBX3ZW", USER, true));
        listener.onPaymentEvent("""
                {"eventId":"PAYMENT_CAPTURED:PAY1","eventType":"PAYMENT_CAPTURED","bookingRef":"AQJBX3ZW","userId":42,"amount":1.00,"currency":"INR"}
                """);

        assertEquals(0, notifications.count());
        assertEquals(1, contacts.count());
        verifyNoInteractions(sender);
    }

    @Test
    void malformedJsonIsRejectedAsNonRetryableParseError() {
        assertThrows(JacksonException.class, () -> listener.onBookingEvent("{not json"));
        assertEquals(0, notifications.count());
    }

    @Test
    void senderFailureKeepsRowPendingAndRedeliverySends() {
        String eventId = UUID.randomUUID().toString();
        String event = bookingEvent(eventId, "BOOKING_EXPIRED", "AQJBX3ZW", USER, false);
        doThrow(new IllegalStateException("SMTP_DOWN")).doNothing().when(sender).send(anyString(), anyString(), anyString());

        assertThrows(IllegalStateException.class, () -> listener.onBookingEvent(event));
        assertEquals(NotificationStatus.PENDING, notifications.findByEventId(eventId).orElseThrow().getStatus());

        listener.onBookingEvent(event);

        Notification notification = notifications.findByEventId(eventId).orElseThrow();
        assertEquals(NotificationStatus.SENT, notification.getStatus());
        assertEquals(1, notifications.count());
        verify(sender, times(2)).send(eq(EMAIL), eq("Booking AQJBX3ZW expired"), anyString());
    }

    @Test
    void myNotificationsReturnsOnlyCallersNotificationsNewestFirst() throws Exception {
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_CONFIRMED", "AQJBX3ZW", USER, false));
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_CANCELLED", "AQJBX3ZW", USER, true));
        listener.onBookingEvent(bookingEvent(UUID.randomUUID().toString(), "BOOKING_CONFIRMED", "OTHER001", 7L, false));

        mockMvc.perform(get("/api/notifications/my")
                        .header("X-User-Id", "42").header("X-User-Email", EMAIL).header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].type").value("BOOKING_CANCELLED"))
                .andExpect(jsonPath("$[1].type").value("BOOKING_CONFIRMED"))
                .andExpect(jsonPath("$[*].bookingRef").value(everyItem(is("AQJBX3ZW"))));

        mockMvc.perform(get("/api/notifications/my")).andExpect(status().isForbidden());
    }

    private String bookingEvent(String eventId, String type, String ref, long userId, boolean refundRequired) {
        return """
                {"eventId":"%s","eventType":"%s","occurredAt":"2026-12-13T14:58:08Z","bookingRef":"%s","userId":%d,
                 "contactEmail":"%s","flightNumber":"AQ-101","departureUtc":"2027-01-02T03:30:00Z","totalAmount":11847.70,
                 "currency":"INR","passengerCount":2,"paymentRef":"PAY1","refundRequired":%s,"futureField":{"x":1}}
                """.formatted(eventId, type, ref, userId, EMAIL, refundRequired);
    }
}
