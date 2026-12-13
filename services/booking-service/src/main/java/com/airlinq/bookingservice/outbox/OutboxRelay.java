package com.airlinq.bookingservice.outbox;

import com.airlinq.bookingservice.config.BookingProperties;
import com.airlinq.bookingservice.entity.BookingOutboxEvent;
import com.airlinq.bookingservice.enums.OutboxStatus;
import com.airlinq.bookingservice.repository.BookingOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final BookingOutboxRepository outbox;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;
    private final BookingProperties.Outbox config;
    private final String topic;
    private final Clock clock;
    private final String owner = "relay-" + UUID.randomUUID().toString().substring(0, 8);

    public OutboxRelay(BookingOutboxRepository outbox, KafkaTemplate<String, String> kafkaTemplate,
                       TransactionTemplate transactionTemplate, BookingProperties properties,
                       @Value("${kafka.topics.booking-events}") String topic, Clock clock) {
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = transactionTemplate;
        this.config = properties.getOutbox();
        this.topic = topic;
        this.clock = clock;
    }

    public int runOnce() {
        int sent = 0;
        for (Long id : outbox.findDueIds(OutboxStatus.PENDING, clock.instant(), PageRequest.of(0, config.getBatchSize()))) {
            if (claim(id) && publish(id)) sent++;
        }
        return sent;
    }

    private boolean claim(Long id) {
        Instant now = clock.instant();
        Integer rows = transactionTemplate.execute(status ->
                outbox.tryClaim(id, owner, now.plus(config.getLease()), now, OutboxStatus.PENDING));
        return rows != null && rows == 1;
    }

    private boolean publish(Long id) {
        BookingOutboxEvent event = outbox.findById(id).orElseThrow();
        try {
            kafkaTemplate.send(topic, event.getBookingRef(), event.getPayload())
                    .get(config.getSendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failed(event, interrupted);
            return false;
        } catch (ExecutionException failure) {
            failed(event, failure.getCause() != null ? failure.getCause() : failure);
            return false;
        } catch (Exception failure) {
            failed(event, failure);
            return false;
        }
        transactionTemplate.executeWithoutResult(status ->
                outbox.markSent(id, owner, clock.instant(), OutboxStatus.PENDING, OutboxStatus.SENT));
        return true;
    }

    private void failed(BookingOutboxEvent event, Throwable failure) {
        int attempt = event.getAttempts() + 1;
        String error = truncate(failure.getClass().getSimpleName() + ": " + failure.getMessage());
        if (attempt >= config.getMaxAttempts()) {
            log.error("Outbox event {} ({}) for booking {} is DEAD after {} attempts: {}", event.getEventId(),
                    event.getEventType(), event.getBookingRef(), attempt, error);
            transactionTemplate.executeWithoutResult(status -> outbox.markDead(event.getId(), owner, error,
                    clock.instant(), OutboxStatus.PENDING, OutboxStatus.DEAD));
            return;
        }
        log.warn("Publishing outbox event {} failed (attempt {}): {}", event.getEventId(), attempt, error);
        Instant now = clock.instant();
        transactionTemplate.executeWithoutResult(status -> outbox.reschedule(event.getId(), owner,
                now.plus(backoff(attempt)), error, now, OutboxStatus.PENDING));
    }

    Duration backoff(int attempt) {
        long factor = 1L << Math.min(attempt - 1, 20);
        Duration delay = config.getBaseBackoff().multipliedBy(factor);
        return delay.compareTo(config.getMaxBackoff()) > 0 ? config.getMaxBackoff() : delay;
    }

    private static String truncate(String message) {
        return message.length() <= 500 ? message : message.substring(0, 500);
    }
}
