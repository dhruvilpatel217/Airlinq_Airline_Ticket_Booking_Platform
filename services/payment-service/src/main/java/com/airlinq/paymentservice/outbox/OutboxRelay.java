package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.config.PaymentProperties;
import com.airlinq.paymentservice.entity.OutboxEvent;
import com.airlinq.paymentservice.entity.Payment;
import com.airlinq.paymentservice.enums.OutboxEventType;
import com.airlinq.paymentservice.enums.OutboxStatus;
import com.airlinq.paymentservice.repository.OutboxEventRepository;
import com.airlinq.paymentservice.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Delivers outbox events at-least-once:
 *   claim (lease) -> run handler (no transaction open) -> DONE | retry with exponential backoff | DEAD
 *
 * At-least-once means a handler can run twice for one event (e.g. the process dies after the
 * remote call but before markDone). That is why every handler's remote call is idempotent:
 * booking confirm dedupes by paymentRef, and refunds are guarded by the payment status.
 */
@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxEventRepository outbox;
    private final PaymentRepository payments;
    private final Map<OutboxEventType, OutboxHandler> handlers = new EnumMap<>(OutboxEventType.class);
    private final TransactionTemplate transactionTemplate;
    private final PaymentProperties.Outbox config;
    private final Clock clock;
    private final String owner = "relay-" + UUID.randomUUID().toString().substring(0, 8);

    public OutboxRelay(OutboxEventRepository outbox, PaymentRepository payments, List<OutboxHandler> handlerBeans,
                       TransactionTemplate transactionTemplate, PaymentProperties properties, Clock clock) {
        this.outbox = outbox;
        this.payments = payments;
        handlerBeans.forEach(handler -> handlers.put(handler.type(), handler));
        this.transactionTemplate = transactionTemplate;
        this.config = properties.outbox();
        this.clock = clock;
    }

    /** One polling round. Safe to run concurrently on many instances (claims are exclusive). */
    public int runOnce() {
        int processed = 0;
        for (Long id : outbox.findDueIds(OutboxStatus.PENDING, clock.instant(), PageRequest.of(0, config.batchSize()))) {
            if (claim(id)) {
                process(id);
                processed++;
            }
        }
        return processed;
    }

    /** Fast path after a capture/refund request: try right away instead of waiting for the next poll. */
    public void deliverNow(Long paymentId, OutboxEventType type) {
        try {
            outbox.findByPaymentIdAndEventType(paymentId, type)
                    .filter(event -> event.getStatus() == OutboxStatus.PENDING)
                    .ifPresent(event -> {
                        if (claim(event.getId())) process(event.getId());
                    });
        } catch (RuntimeException failure) {
            log.warn("Immediate delivery of {} for payment {} failed; the relay will retry: {}", type, paymentId, failure.getMessage());
        }
    }

    private boolean claim(Long eventId) {
        Instant now = clock.instant();
        Integer rows = transactionTemplate.execute(status -> outbox.tryClaim(eventId, owner, now.plus(config.lease()), now, OutboxStatus.PENDING));
        return rows != null && rows == 1;
    }

    private void process(Long eventId) {
        OutboxEvent event = outbox.findById(eventId).orElseThrow();
        Payment payment = payments.findById(event.getPaymentId()).orElseThrow();
        try {
            handlers.get(event.getEventType()).handle(payment);
            transactionTemplate.executeWithoutResult(status ->
                    outbox.markDone(eventId, owner, clock.instant(), OutboxStatus.PENDING, OutboxStatus.DONE));
        } catch (PermanentFailure permanent) {
            log.error("Outbox event {} ({}) for payment {} is DEAD: {}", eventId, event.getEventType(), payment.getPaymentRef(), permanent.getMessage());
            transactionTemplate.executeWithoutResult(status -> outbox.markDead(eventId, owner, truncate(permanent.getMessage()),
                    clock.instant(), OutboxStatus.PENDING, OutboxStatus.DEAD));
        } catch (RuntimeException retryable) {
            int attempt = event.getAttempts() + 1;
            if (attempt >= config.maxAttempts()) {
                log.error("Outbox event {} gave up after {} attempts", eventId, attempt);
                transactionTemplate.executeWithoutResult(status -> outbox.markDead(eventId, owner,
                        truncate("MAX_ATTEMPTS: " + retryable.getMessage()), clock.instant(), OutboxStatus.PENDING, OutboxStatus.DEAD));
                return;
            }
            Instant next = clock.instant().plus(backoff(attempt));
            transactionTemplate.executeWithoutResult(status -> outbox.reschedule(eventId, owner, next,
                    truncate(retryable.getMessage()), clock.instant(), OutboxStatus.PENDING));
        }
    }

    /** base * 2^(attempt-1), capped: 5s, 10s, 20s, 40s ... up to 10 min. */
    Duration backoff(int attempt) {
        long factor = 1L << Math.min(attempt - 1, 20);
        Duration delay = config.baseBackoff().multipliedBy(factor);
        return delay.compareTo(config.maxBackoff()) > 0 ? config.maxBackoff() : delay;
    }

    private static String truncate(String message) {
        if (message == null) return "unknown error";
        return message.length() <= 500 ? message : message.substring(0, 500);
    }
}
