# AirLinq — Notification Service (Kafka Consumer, Idempotent Delivery & Event-Carried State)

> Port: **5011** · Database: **airlinq_notification_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Consumes: **`booking-events`, `payment-events`** (group `notification-service`)

The notification service tells customers what happened to their booking: confirmed, cancelled, expired, failed with a refund, refund processed. It has no synchronous dependencies: everything it needs arrives on Kafka. It is the platform's purely **event-driven** consumer, and the place where at-least-once delivery has to be turned into "the customer gets each email once" (or, in the worst case, twice, never zero times).

Event contract (topics, fields, `eventId`, DLT naming, retry policy): [docs/kafka-events.md](../../docs/kafka-events.md).

---

## Table of Contents

1. [Architecture](#1-architecture)
2. [Events consumed](#2-events-consumed)
3. [Data model](#3-data-model)
4. [Processing flow and idempotency](#4-processing-flow-and-idempotency)
5. [Failure handling and dead-letter topics](#5-failure-handling-and-dead-letter-topics)
6. [API](#6-api)
7. [Code layout](#7-code-layout)
8. [Configuration](#8-configuration)
9. [Design decisions](#9-design-decisions)

---

## 1. Architecture

```text
booking-service ──outbox──> [booking-events] ──┐
                                               ├──> NotificationEventListener ──> NotificationServiceImpl
payment-service ──outbox──> [payment-events] ──┘        (JSON -> event class)        │
                                                                                      ├─ upsert booking_contacts  (booking-events only)
                                                                                      ├─ insert notifications PENDING (unique event_id)
                                                                                      ├─ NotificationSender.send()   (LogNotificationSender)
                                                                                      └─ mark SENT
                                                    failures ──> DefaultErrorHandler ──retry 6x──> <topic>.notification-service.DLT

Customer ──GET /api/notifications/my──> Gateway :8080 ──X-User-*──> Notification Service :5011 ──> MySQL airlinq_notification_db
```

- **Sender abstraction:** `NotificationSender` has one implementation, `LogNotificationSender`, which logs `EMAIL to <recipient> subject "<subject>"`. An SMTP/SES/SNS sender is a drop-in replacement; nothing else changes.
- **No calls to other services.** The recipient's email comes from the events themselves (see §3, `booking_contacts`), so a booking-service outage never blocks notifications.

---

## 2. Events consumed

| Topic | eventType | Notification | Subject |
|---|---|---|---|
| `booking-events` | `BOOKING_CONFIRMED` | `BOOKING_CONFIRMED` | `Booking <ref> confirmed` (body: flight, departure, passengers, total) |
| `booking-events` | `BOOKING_CANCELLED` | `BOOKING_CANCELLED` | `Booking <ref> cancelled` (body mentions the refund when `refundRequired`) |
| `booking-events` | `BOOKING_EXPIRED` | `BOOKING_EXPIRED` | `Booking <ref> expired` (payment not received in time) |
| `booking-events` | `BOOKING_FAILED` | `BOOKING_FAILED`, **only if `refundRequired=true`** | `We could not confirm booking <ref>` |
| `payment-events` | `PAYMENT_REFUNDED` | `PAYMENT_REFUNDED` | `Refund of <currency> <amount> processed for booking <ref>` |
| either | `PAYMENT_CAPTURED`, `PAYMENT_REJECTED`, unknown types | none (contact data is still recorded) | |

A `BOOKING_FAILED` without a refund means the customer never paid; there is nothing to tell them beyond what the booking API already returned. `PAYMENT_REJECTED` is skipped because it always ends in `PAYMENT_REFUNDED`, which is the message the customer cares about.

All templates live in `NotificationTemplates` (`String.format`), so the wording is in one place.

**Parsing:** the payload is a plain JSON string read with Spring's Jackson 3 `JsonMapper` into `BookingEvent` / `PaymentEvent`. Both ignore unknown fields and use only wrapper types (`Long`, `Boolean`, `Integer`, `BigDecimal`), so a producer can add or omit fields without breaking this consumer.

---

## 3. Data model

### `notifications`

| Column | Type | Notes |
|---|---|---|
| `id` | BIGINT PK | |
| `event_id` | VARCHAR(100) | **unique** (`uk_notification_event_id`): the idempotency key |
| `user_id` | BIGINT | owner, for `GET /my` |
| `booking_ref` | VARCHAR(20) | |
| `type` | VARCHAR(30) | `NotificationType` |
| `channel` | VARCHAR(10) | `EMAIL` |
| `recipient` | VARCHAR(150) | email, or `user:<id>` if unknown |
| `subject` / `body` | VARCHAR(200) / VARCHAR(2000) | rendered once, stored, re-sent verbatim on retry |
| `status` | VARCHAR(10) | `PENDING` → `SENT` (`FAILED` reserved for a sender that reports permanent failure) |
| `created_at`, `sent_at` | DATETIME(6) | |

Index `idx_notification_user_created (user_id, created_at)` serves the "my notifications, newest first" query. Enums are stored as `VARCHAR` (`@JdbcTypeCode(SqlTypes.VARCHAR)`), not MySQL `ENUM`, so adding a type is not a schema change.

### `booking_contacts` (local read model)

| Column | Notes |
|---|---|
| `booking_ref` | PK |
| `user_id`, `contact_email`, `flight_number`, `departure_utc` | latest non-null value seen on a booking event |
| `updated_at` | |

This is **event-carried state transfer**: booking-events carry the contact email, payment-events do not. Every booking event that has contact data upserts this row (null fields never overwrite known values), and `PAYMENT_REFUNDED` looks the recipient up here. Both topics are keyed by `bookingRef`, so events of one booking are ordered **within** each topic, but not **across** the two topics: a refund can arrive before the booking event that carries the email (see §5).

---

## 4. Processing flow and idempotency

Kafka delivery is at-least-once (outbox relay retries, consumer rebalances, redelivery after a crash), so the same event can arrive more than once. Deduplication is on `eventId`:

```text
handle(event)
 1. upsert booking_contacts                       (booking-events)
 2. map eventType -> type + rendered content      (ignored types stop here)
 3. row = SELECT notifications WHERE event_id = ?
      row.status == SENT     -> skip (duplicate)
      row.status == PENDING  -> a previous attempt failed: re-send the stored content
      no row                 -> INSERT PENDING (own transaction, committed)
                                  unique violation on event_id -> another consumer owns it: skip
 4. sender.send(recipient, subject, body)         (no DB transaction open)
 5. UPDATE status = SENT, sent_at = now
```

- **Sender throws:** the exception propagates out of the listener; the row stays `PENDING`; the error handler redelivers the record and step 3 re-sends it.
- **No transaction around the whole handler**, on purpose. One wrapping transaction would roll back the `PENDING` row when the send fails and would hold a DB connection during a network call.
- **The window:** a crash after step 4 and before step 5 leaves the row `PENDING`, so the redelivered event sends the email a second time. That is the at-least-once trade-off: a rare duplicate email is acceptable, a lost one is not. Closing the window completely would need the provider to dedupe on an idempotency key (e.g. pass `eventId` as the provider's message id), which is where a real SES/SMTP sender would put it.

---

## 5. Failure handling and dead-letter topics

Configured in `KafkaConfig`: a `CommonErrorHandler` bean (picked up by Spring Boot's listener container factory) and the `ConsumerRecordRecoverer` it calls when retries are exhausted.

| Situation | Behaviour |
|---|---|
| Transient error (DB down, sender down) | `DefaultErrorHandler` retries in place: `ExponentialBackOffWithMaxRetries(6)`, 1 s, ×2, max 30 s (1, 2, 4, 8, 16, 30 s) |
| Still failing after 6 retries | `DeadLetterPublishingRecoverer` publishes the original record to `<topic>.notification-service.DLT` (partition -1 = let Kafka choose), offset is committed, partition moves on |
| Unparseable JSON (`tools.jackson.core.JacksonException`) | marked **not retryable**: goes straight to the DLT (the classifier traverses causes, so the wrapping `ListenerExecutionFailedException` doesn't hide it) |
| `PAYMENT_REFUNDED` before its booking event (`RecipientNotYetKnownException`) | retried in place with the same backoff; after 6 retries it is **not** dead-lettered: the email goes to the fallback recipient `user:<userId>` |
| Unknown `eventType`, missing `eventId`/`bookingRef`, null payload | skipped and logged, offset committed |

**Cross-topic ordering.** Kafka orders records per partition only, so `PAYMENT_REFUNDED` (payment-events) can be consumed before `BOOKING_CONFIRMED` (booking-events) of the same booking. This was seen in the Docker end-to-end run, where booking-service's first send was slow. When the refund arrives and `booking_contacts` has no email yet, the handler throws `RecipientNotYetKnownException` before creating a notification row. The error handler retries in place (1 s, 2 s, ...), and by the first retry the booking event has normally arrived and filled in the contact. If retries are exhausted, the custom `ConsumerRecordRecoverer` in `KafkaConfig` finds that exception in the cause chain (it arrives wrapped in `ListenerExecutionFailedException`), parses the record and calls `handlePaymentEventWithFallbackRecipient`, which sends to `user:<userId>` through the same idempotent `deliver` path. Every other exception is passed on to the `DeadLetterPublishingRecoverer` unchanged.

DLT topics: `booking-events.notification-service.DLT`, `payment-events.notification-service.DLT`. The DLT record keeps the original key and value, with Spring Kafka's exception headers (`kafka_dlt-exception-message`, original topic/partition/offset), so it can be inspected and replayed. Replaying is safe because processing is idempotent.

Listener settings: `ack-mode: record` (offset committed after each record is handled), `auto-offset-reset: earliest` (a new consumer group starts from the beginning of retained events rather than missing them).

---

## 6. API

### `GET /api/notifications/my`

Authenticated customer (any role). Returns the caller's 50 most recent notifications, newest first.

```json
[
  {
    "id": 12,
    "bookingRef": "AQJBX3ZW",
    "type": "BOOKING_CONFIRMED",
    "channel": "EMAIL",
    "recipient": "riya@example.com",
    "subject": "Booking AQJBX3ZW confirmed",
    "body": "Your booking AQJBX3ZW is confirmed.\nFlight: AQ-101\n...",
    "status": "SENT",
    "createdAt": "2026-12-13T14:58:09.120Z",
    "sentAt": "2026-12-13T14:58:09.131Z"
  }
]
```

**Authentication:** same as the other services. The gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`; `HeaderAuthenticationFilter` turns them into the security principal (`userId` as a `Long`, authority `ROLE_<role>`). Requests without all three headers get `403`. `/actuator/health` and `/actuator/info` are open. The gateway needs the route `Path=/api/notifications/**` → `lb://notification-service`.

| HTTP | Code | When |
|---|---|---|
| 403 | `ACCESS_DENIED` / Spring Security default | No or incomplete identity headers |

---

## 7. Code layout

```text
com.airlinq.notificationservice
├── config/        KafkaConfig (error handler, recoverer, DLT), SecurityConfig, HeaderAuthenticationFilter
├── listener/      NotificationEventListener          @KafkaListener per topic, JSON -> event
├── event/         BookingEvent, PaymentEvent         contract classes (wrapper types, ignore unknown)
├── service/       NotificationService, NotificationTemplates, NotificationContent
│   └── impl/      NotificationServiceImpl            contact upsert, idempotent deliver, query
├── sender/        NotificationSender, LogNotificationSender
├── entity/        Notification, BookingContact
├── repository/    NotificationRepository, BookingContactRepository
├── controller/    NotificationController             GET /api/notifications/my
└── dto/, enums/, exception/, util/CurrentUser
```

---

## 8. Configuration

| Env var | Default | Used for |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `localhost` / `3306` / `airlinq_notification_db` | MySQL (database auto-created) |
| `DB_USERNAME` / `DB_PASSWORD` | `root` / (required) | MySQL |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:29092` | Kafka |
| `EUREKA_URL` | `http://localhost:8761/eureka` | Service registry |

```yaml
spring.kafka:
  consumer: { group-id: notification-service, auto-offset-reset: earliest }   # String key/value deserializers
  producer: { }                                                              # String serializers, used only by the DLT recoverer
  listener: { ack-mode: record }
kafka.topics: { booking-events: booking-events, payment-events: payment-events }
```

Health check: `GET /actuator/health`.

---

## 9. Design decisions

| Decision | Why | Cost |
|---|---|---|
| **Dedupe on `eventId` with a unique constraint** | The database, not an in-memory cache, decides "already handled"; works across restarts and multiple instances | One extra SELECT/INSERT per event |
| **Insert `PENDING` before sending, mark `SENT` after** | A failed send leaves a row the retry can pick up; a duplicate delivery of an already sent event is a no-op | Crash between send and mark → one duplicate email (at-least-once, never at-most-once) |
| **Throw on sender failure instead of marking `FAILED`** | Reuses Kafka's retry/backoff/DLT instead of a second retry mechanism (scheduler + status polling) | A long provider outage blocks the partition for ~1 min per record before it goes to the DLT |
| **Local `booking_contacts` read model** instead of calling booking-service | No runtime coupling: notifications keep working when booking-service is down; no synchronous call inside a consumer | Eventually consistent copy; a refund for a booking whose events were never seen goes to `user:<id>` |
| **Missing cross-topic state: retry in place, then fall back** (instead of a parking table or a call to booking-service) | Reuses the existing backoff; the common case (booking event a few hundred ms late) resolves on the first retry; nothing extra to store or schedule | While retrying, the payment-events partition is blocked for at most about a minute (1+2+4+8+16+30 s), which is acceptable for notifications |
| **Content rendered once and stored** | Retries send exactly what was first rendered; the API shows what the customer received | Template changes don't apply to stored rows (intended) |
| **JSON strings, no shared event classes** | Producers and consumers share only the documented contract; each service evolves its classes independently | Contract enforced by docs and tests, not the compiler |
| **Per-consumer DLT (`<topic>.<group>.DLT`)** | A poison message for this service doesn't affect booking/payment consumers of the same topic, and can be replayed for this group only | One more topic per consumer |
| **Enums as `VARCHAR`** | Adding a notification type needs no `ALTER TABLE` | No DB-level value check |
