package com.airlinq.notificationservice.service.impl;

import com.airlinq.notificationservice.dto.response.NotificationResponse;
import com.airlinq.notificationservice.entity.BookingContact;
import com.airlinq.notificationservice.entity.Notification;
import com.airlinq.notificationservice.enums.NotificationChannel;
import com.airlinq.notificationservice.enums.NotificationStatus;
import com.airlinq.notificationservice.enums.NotificationType;
import com.airlinq.notificationservice.event.BookingEvent;
import com.airlinq.notificationservice.event.PaymentEvent;
import com.airlinq.notificationservice.exception.RecipientNotYetKnownException;
import com.airlinq.notificationservice.repository.BookingContactRepository;
import com.airlinq.notificationservice.repository.NotificationRepository;
import com.airlinq.notificationservice.sender.NotificationSender;
import com.airlinq.notificationservice.service.NotificationContent;
import com.airlinq.notificationservice.service.NotificationService;
import com.airlinq.notificationservice.service.NotificationTemplates;
import com.airlinq.notificationservice.util.CurrentUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

// No surrounding transaction on purpose: the PENDING row must survive a failed send so the retry re-sends it.
@Service
public class NotificationServiceImpl implements NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationServiceImpl.class);

    private final NotificationRepository notificationRepository;
    private final BookingContactRepository contactRepository;
    private final NotificationSender sender;
    private final CurrentUser currentUser;

    public NotificationServiceImpl(NotificationRepository notificationRepository, BookingContactRepository contactRepository,
                                   NotificationSender sender, CurrentUser currentUser) {
        this.notificationRepository = notificationRepository;
        this.contactRepository = contactRepository;
        this.sender = sender;
        this.currentUser = currentUser;
    }

    @Override
    public void handleBookingEvent(BookingEvent event) {
        if (event.getBookingRef() == null) {
            log.warn("Skipping booking event {} without bookingRef", event.getEventId());
            return;
        }
        BookingContact contact = upsertContact(event);

        NotificationType type;
        NotificationContent content;
        switch (event.getEventType() == null ? "" : event.getEventType()) {
            case "BOOKING_CONFIRMED" -> {
                type = NotificationType.BOOKING_CONFIRMED;
                content = NotificationTemplates.bookingConfirmed(event, contact);
            }
            case "BOOKING_CANCELLED" -> {
                type = NotificationType.BOOKING_CANCELLED;
                content = NotificationTemplates.bookingCancelled(event);
            }
            case "BOOKING_EXPIRED" -> {
                type = NotificationType.BOOKING_EXPIRED;
                content = NotificationTemplates.bookingExpired(event);
            }
            case "BOOKING_FAILED" -> {
                if (!Boolean.TRUE.equals(event.getRefundRequired())) return;
                type = NotificationType.BOOKING_FAILED;
                content = NotificationTemplates.bookingFailed(event);
            }
            default -> {
                return;
            }
        }

        deliver(event.getEventId(), type, contact.getUserId(), event.getBookingRef(), recipient(contact), content);
    }

    @Override
    public void handlePaymentEvent(PaymentEvent event) {
        handleRefund(event, false);
    }

    @Override
    public void handlePaymentEventWithFallbackRecipient(PaymentEvent event) {
        handleRefund(event, true);
    }

    private void handleRefund(PaymentEvent event, boolean allowFallbackRecipient) {
        if (!"PAYMENT_REFUNDED".equals(event.getEventType())) return;

        BookingContact contact = event.getBookingRef() == null ? null : contactRepository.findById(event.getBookingRef()).orElse(null);
        if (contact == null) {
            contact = new BookingContact();
        }
        if (event.getUserId() != null) {
            contact.setUserId(event.getUserId());
        }

        // payment-events and booking-events are not ordered relative to each other: wait for the booking event first
        boolean alreadyRecorded = event.getEventId() != null && notificationRepository.findByEventId(event.getEventId()).isPresent();
        if (contact.getContactEmail() == null && !allowFallbackRecipient && !alreadyRecorded) {
            throw new RecipientNotYetKnownException("RECIPIENT_NOT_YET_KNOWN");
        }

        deliver(event.getEventId(), NotificationType.PAYMENT_REFUNDED, contact.getUserId(), event.getBookingRef(),
                recipient(contact), NotificationTemplates.paymentRefunded(event));
    }

    @Override
    public List<NotificationResponse> getMyNotifications() {
        Long userId = currentUser.requireId();
        return notificationRepository.findTop50ByUserIdOrderByCreatedAtDescIdDesc(userId).stream()
                .map(this::toResponse)
                .toList();
    }

    private BookingContact upsertContact(BookingEvent event) {
        BookingContact contact = contactRepository.findById(event.getBookingRef()).orElse(null);
        if (contact == null) {
            contact = new BookingContact();
            contact.setBookingRef(event.getBookingRef());
        }

        boolean changed = false;
        if (event.getUserId() != null) {
            contact.setUserId(event.getUserId());
            changed = true;
        }
        if (event.getContactEmail() != null) {
            contact.setContactEmail(event.getContactEmail());
            changed = true;
        }
        if (event.getFlightNumber() != null) {
            contact.setFlightNumber(event.getFlightNumber());
            changed = true;
        }
        if (event.getDepartureUtc() != null) {
            contact.setDepartureUtc(event.getDepartureUtc());
            changed = true;
        }

        if (changed) {
            return contactRepository.save(contact);
        }
        return contact;
    }

    private void deliver(String eventId, NotificationType type, Long userId, String bookingRef, String recipient,
                         NotificationContent content) {
        if (eventId == null || eventId.isBlank()) {
            log.warn("Skipping {} for booking {}: event has no eventId", type, bookingRef);
            return;
        }

        Notification notification = notificationRepository.findByEventId(eventId).orElse(null);
        if (notification != null && notification.getStatus() == NotificationStatus.SENT) {
            log.info("Event {} already notified, skipping duplicate", eventId);
            return;
        }

        if (notification == null) {
            notification = new Notification();
            notification.setEventId(eventId);
            notification.setUserId(userId);
            notification.setBookingRef(bookingRef);
            notification.setType(type);
            notification.setChannel(NotificationChannel.EMAIL);
            notification.setRecipient(recipient);
            notification.setSubject(content.getSubject());
            notification.setBody(content.getBody());
            notification.setStatus(NotificationStatus.PENDING);
            try {
                notification = notificationRepository.saveAndFlush(notification);
            } catch (DataIntegrityViolationException ex) {
                if (notificationRepository.findByEventId(eventId).isPresent()) {
                    log.info("Event {} is being notified by another consumer, skipping duplicate", eventId);
                    return;
                }
                throw ex;
            }
        }

        sender.send(notification.getRecipient(), notification.getSubject(), notification.getBody());

        notification.setStatus(NotificationStatus.SENT);
        notification.setSentAt(Instant.now());
        notificationRepository.save(notification);
    }

    private String recipient(BookingContact contact) {
        if (contact.getContactEmail() != null) return contact.getContactEmail();
        return "user:" + contact.getUserId();
    }

    private NotificationResponse toResponse(Notification notification) {
        return NotificationResponse.builder()
                .id(notification.getId())
                .bookingRef(notification.getBookingRef())
                .type(notification.getType())
                .channel(notification.getChannel())
                .recipient(notification.getRecipient())
                .subject(notification.getSubject())
                .body(notification.getBody())
                .status(notification.getStatus())
                .createdAt(notification.getCreatedAt())
                .sentAt(notification.getSentAt())
                .build();
    }
}
