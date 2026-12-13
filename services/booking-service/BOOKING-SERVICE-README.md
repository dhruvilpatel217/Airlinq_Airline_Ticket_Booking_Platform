# AirLinq — Booking Service (Orchestrated Saga, Idempotency & Booking Lifecycle)

> Port: **5003** · Database: **airlinq_booking_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Kafka: consumes **`payment-events`**, publishes **`booking-events`** ([contract](../../docs/kafka-events.md))

Booking is where the platform stops being a set of independent services and becomes a **distributed transaction**: one booking touches pricing (the price), flight-ops (the flight), seat-service (the inventory) and payment-service (the money). There is no shared database and no 2-phase commit, so every step can fail independently, and the service has to stay correct anyway.

This service is the **saga orchestrator**. How it handles the failure cases of a checkout:

- What if the user double-clicks "Book"? → **Idempotency key** (+ request fingerprint), proven with 20 concurrent duplicates.
- What if seat-service times out after holding the seats? → **Compensation** (release), with the intent persisted first.
- What if the compensation call also fails? → A **persisted pending action** retried by a background job until done.
- What if payment arrives after the booking expired? → **Re-hold** the seats if they're still free, otherwise **refund**.
- What if the user cancels while the payment is being confirmed? → Conditional state transitions detect it; the seats are given back and a refund is flagged.
- What if the service crashes mid-saga? → A recovery job fails stuck bookings and releases their seats.
- What if a state change commits but the event about it is lost? → **Transactional outbox**: the event row is written in the same DB transaction as the transition, then relayed to Kafka.
- What if Kafka delivers `PAYMENT_CAPTURED` twice? → Confirm is idempotent; rejections have a deterministic `eventId`, so a redelivery never produces a second event.

---

## Table of Contents

1. [Scope](#1-scope)
2. [Key design concepts](#2-key-design-concepts)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [The saga step by step](#4-the-saga-step-by-step)
5. [Booking state machine](#5-booking-state-machine)
6. [Idempotency](#6-idempotency)
7. [Failure handling and compensation](#7-failure-handling-and-compensation)
8. [Payment confirmation and race conditions](#8-payment-confirmation-and-race-conditions)
9. [Events (Kafka)](#9-events-kafka)
10. [Background jobs](#10-background-jobs)
11. [Authorization and trust boundaries](#11-authorization-and-trust-boundaries)
12. [Database design](#12-database-design)
13. [Low Level Design (LLD)](#13-low-level-design-lld)
14. [API contract](#14-api-contract)
15. [Error codes](#15-error-codes)
16. [Configuration](#16-configuration)
17. [Testing](#17-testing)
18. [Design trade-offs](#18-design-trade-offs)

---

## 1. Scope

**In scope**

| Capability | Actor |
|---|---|
| Create booking from a price quote + passengers + chosen seats | Customer |
| View own booking, list own bookings | Customer (admin can view any) |
| Cancel (before payment, or confirmed bookings until 2 h before departure) | Customer |
| Confirm booking after payment (incl. late payment) | `PAYMENT_CAPTURED` event from payment-service |
| Publish booking lifecycle events (`BOOKING_*`, `PAYMENT_REJECTED`) | Outbox relay → `booking-events` |
| Expire unpaid bookings, recover stuck sagas, retry seat-service calls | System jobs |

**Out of scope:** charging money and refunds (payment-service; this service flags `refundRequired` and emits `PAYMENT_REJECTED`), tickets/boarding passes, sending notifications (notification-service consumes `booking-events`), infants on lap.

**Dependencies**

| Service | Call | Why |
|---|---|---|
| pricing-service | `GET /api/pricing/quotes/{quoteId}` | The frozen price, cabin, fare and passenger count |
| flight-ops-service | `GET /api/flight-instance/{id}` | Still sellable? Departure time (passenger ages, cancellation window) |
| seat-service | `GET /api/seat-instances/flight-instance/{id}?cabinClass=` | Seats belong to the quoted cabin and look free |
| seat-service (internal) | `hold`, `confirm`, `release`, `cancel` | The inventory saga steps |
| payment-service (internal) | `POST /internal/payments/refunds` | Refund a cancelled paid booking |
| Kafka | consume `payment-events`, produce `booking-events` | Payment → booking hand-off; lifecycle fan-out |

**Callers:** payment-service → `GET /internal/bookings/{ref}` (amount/status before taking money). `POST /internal/bookings/{ref}/confirm` stays for manual replay of dead-lettered records.

---

## 2. Key design concepts

| Concept | Where | Why it matters |
|---|---|---|
| **Orchestrated saga** | `BookingServiceImpl`, `BookingConfirmationServiceImpl` | Multi-service workflow without distributed transactions |
| **Idempotency key + request fingerprint** | `POST /api/bookings`, `RequestFingerprint` | Double-clicks and client retries never create two bookings |
| **Compensating actions** | release on unknown hold outcome, cancel on dead-booking payment | Undo remote side effects |
| **Persisted pending action ("outbox-lite")** | `seat_sync_action` column, `SeatSync` | Intent survives crashes; retried until done |
| **Distinguishing "no" from "unknown"** | `FeignConfig` keeps downstream error codes | 409 = definitive (no undo), timeout/5xx = unknown (undo) |
| **State machine via conditional UPDATEs** | `BookingRepository` | Payment vs expiry vs cancel races have exactly one winner |
| **Recovery jobs** | `BookingMaintenanceJobs` | The saga finishes even if the request that started it died |
| **Transactional outbox** | `booking_outbox`, `BookingStateStore`, `OutboxRelay` | Every transition and its event commit atomically; no dual write |
| **Idempotent Kafka consumer + DLT** | `PaymentEventListener`, `KafkaConfig` | At-least-once delivery is safe; poison/failed records are parked, not lost |
| **Server-side price** | Amount comes from the quote, never the client | Tamper-proof pricing |

---

## 3. High Level Design (HLD)

```text
                       ┌──────────────── API Gateway :8080 ───────────────┐
Customer ──/api/bookings/**──>                                            │
                       └──────────────────────┬────────────────────────────┘
                                              v
                                  Booking Service :5003  (orchestrator)
                     ┌────────────────┬───────┴─────────┬───────────────────────┐
                     v                v                 v                       │
            Pricing :5006     Flight Ops :5005    Seat Service :5007            │
            (quote = price)   (flight status)     (/internal: hold/confirm/     │
                                                    release/cancel)             │
                                                                                │
Payment Service :5010 ──GET /internal/bookings/{ref} (not via gateway)─────────┘
       │                                      │
       │ payment-events                       v
       │ (PAYMENT_CAPTURED)         MySQL airlinq_booking_db
       v                            (bookings, booking_passengers, booking_outbox)
    Kafka ──> PaymentEventListener ──> confirm          │
       ^                                                │ OutboxRelay (1 s)
       └──────────────── booking-events <───────────────┘
                (BOOKING_*, PAYMENT_REJECTED) ──> payment-service, notification-service
```

### Why orchestration, not choreography?

| | Orchestration (chosen) | Choreography (events) |
|---|---|---|
| Flow visible in | One class | Spread across services' event handlers |
| Adding a step | Edit the orchestrator | New events + subscribers |
| Debugging a stuck booking | Read one row (`status`, `seat_sync_action`, `failure_reason`) | Correlate events across services |
| Coupling | Orchestrator knows the participants | Looser |

For a checkout with 4 participants and strict ordering (price → seats → money), orchestration is simpler to reason about and to explain. Events are used where the caller should not wait or be coupled: payment → booking (`PAYMENT_CAPTURED`) and the post-transition fan-out (`booking-events` to payment-service and notification-service). The booking saga itself is still orchestrated here.

---

## 4. The saga step by step

```text
POST /api/bookings   (Idempotency-Key: 7f3c...)
 1. Seen this key for this user?          yes ──> same body? return that booking (200, Idempotent-Replayed)
                                                   different body? 422
 2. Validate (no DB transaction open):
      quote   (pricing)    not expired, passengerCount matches, belongs to caller
      flight  (flight-ops) SCHEDULED/DELAYED, not departed
      passengers           type from age on travel date; >= 1 adult; no infants
      seats   (seat-svc)   all in quoted cabin, all AVAILABLE (fail fast)
 3. INSERT booking (INITIATED)            unique (user_id, idempotency_key) ──> loser of a race replays the winner
 4. seat-service hold(all seats, holdRef = bookingRef)
      ok         ──> PAYMENT_PENDING, expiresAt = min(now + 10 min, hold expiry)
      409        ──> FAILED (SEATS_UNAVAILABLE); nothing held, nothing to undo
      timeout/5xx──> FAILED + seat_sync_action = RELEASE, then release()  (compensation)
 5. Customer pays ──> payment-service ──> PAYMENT_CAPTURED (Kafka) ──> confirm (§8)
```

**Price integrity:** the body carries a `quoteId`, never an amount. The amount, cabin, fare and flight all come from pricing-service's quote, read server-side with the caller's identity (someone else's quote is a 404).

---

## 5. Booking state machine

```text
 INITIATED ──seats held──> PAYMENT_PENDING ──payment──> CONFIRMED ──cancel (≥2h before dep.)──> CANCELLED
    │                         │        │                     ^
    │ 409 / error / crash     │ cancel │ deadline passed     │ late payment, seats re-held
    v                         v        v                     │
  FAILED                  CANCELLED  EXPIRED ────────────────┘
                                       │ late payment, seats gone
                                       v
                                     FAILED (refundRequired)
```

Every arrow is a conditional UPDATE, e.g.

```sql
UPDATE bookings SET status='CONFIRMED', payment_id=?, confirmed_at=?, seat_sync_action='NONE', version=version+1
 WHERE id=? AND status IN ('PAYMENT_PENDING','EXPIRED')
```

The row count tells the caller whether it won. Payment confirm, expiry job and user cancel can race on one booking; exactly one transition succeeds, and the losers re-read and react (§8).

---

## 6. Idempotency

**Problem:** the client sends `POST /api/bookings`, the network drops the response, the client retries. Without protection: two bookings, two seat holds, maybe two charges.

**Design**

| Piece | Purpose |
|---|---|
| `Idempotency-Key` header (required, 8–64 chars) | Client-generated, one per checkout attempt |
| `UNIQUE (user_id, idempotency_key)` | The database, not application code, guarantees one booking per key |
| `request_hash` (SHA-256 of the normalised body) | Same key + different body = client bug → `422`, not a silent wrong replay |
| Insert **before** calling seat-service | The key is claimed before any side effect, so a duplicate never reaches seat-service |

**Concurrent duplicates:** 20 identical requests arrive together. All pass step 1 (nothing stored yet), all validate, all try to INSERT. InnoDB lets one insert through; the others block on the unique index until it commits, then get a duplicate-key error, re-read the winner and **replay it**. Result: 1 booking, 1 seat hold, 20 identical responses (1 × `201`, 19 × `200 Idempotent-Replayed`). This is tested (§17).

Keys are scoped per user (two users can use the same key value) and kept with the booking (no TTL table needed at this scale).

---

## 7. Failure handling and compensation

### 7.1 "No" vs "unknown"

| Seat-service answer | Meaning | Action |
|---|---|---|
| `200` | Seats held | Continue |
| `409 SEATS_UNAVAILABLE` | Definitive no; the all-or-nothing hold held **nothing** | `FAILED`, no compensation |
| timeout / 5xx / connection refused | **Unknown**: the hold may have committed before the response was lost | `FAILED` + compensate with `release(bookingRef)` |

`FeignConfig` parses the downstream `ApiError.code`, so the saga can tell these apart. (flight-service's decoder maps every downstream error to 503; here that would make "seats taken" look like "service down".)

### 7.2 Persist intent, then act ("outbox-lite")

```text
1. UPDATE bookings SET status='FAILED', seat_sync_action='RELEASE' WHERE id=? AND status='INITIATED'   (committed)
2. seat-service release(bookingRef)
3. UPDATE bookings SET seat_sync_action='NONE' WHERE id=? AND seat_sync_action='RELEASE'
```

If step 2 fails or the process dies after step 1, the row still says `RELEASE`, and `BookingMaintenanceJobs.retrySeatSync` repeats step 2 until seat-service confirms. `release`/`cancel` are idempotent in seat-service, so repeating them is safe. This is the transactional-outbox idea applied to a single column: the state change and the obligation it creates are committed atomically.

The same pattern is used for user cancellation (`CANCELLED` + `RELEASE` or `CANCEL`) and for a payment that hits a dead booking (`CANCEL` + `refundRequired`).

**Last line of defence:** seat holds expire on their own in seat-service (lazy expiry). Even if every release attempt failed forever, held seats would become available after the hold TTL.

### 7.3 Never hold a DB transaction across a network call

`BookingStateStore` runs every transition in its own short transaction. Remote calls happen between commits, never inside one. Otherwise a 3-second seat-service timeout would hold a pooled connection and row locks for 3 seconds per request, and the pool would collapse under load.

---

## 8. Payment confirmation and race conditions

`BookingConfirmationService.confirm(ref, paymentId, amount)`, driven by a `PAYMENT_CAPTURED` event (or `POST /internal/bookings/{ref}/confirm` for manual replay). Every "refund" outcome below becomes a `PAYMENT_REJECTED` event (§9.2):

```text
already CONFIRMED with this paymentId  → return it (idempotent)
already CONFIRMED with another payment → ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT (refund the 2nd)
not PAYMENT_PENDING / EXPIRED          → BOOKING_NOT_CONFIRMABLE_<status> (refund)
amount ≠ booking total                 → AMOUNT_MISMATCH (refund)

1. seat-service confirm (HELD → BOOKED)
     HOLD_LOST? (hold expired and was released) → re-hold with the same ref, then confirm
     re-hold says SEATS_UNAVAILABLE           → FAILED, refundRequired, SEATS_LOST_AFTER_PAYMENT
2. UPDATE ... SET CONFIRMED WHERE status IN (PAYMENT_PENDING, EXPIRED)   (+ BOOKING_CONFIRMED outbox row)
     0 rows? re-read:
       CONFIRMED by this payment → idempotent success (concurrent duplicate confirm)
       CANCELLED meanwhile       → seats are BOOKED for a dead booking: CANCEL them, refundRequired, reject
```

**Why seats first, booking second?** If the booking were marked `CONFIRMED` first and the seat confirm then failed, a confirmed booking would have no seat. Confirming seats first means the worst case is "seats booked, booking not confirmed", which step 2's fallback repairs (cancel the seats, refund).

| Interleaving | Outcome |
|---|---|
| Expiry job releases seats, then late payment arrives | Re-hold succeeds (seats still free) → `CONFIRMED` |
| Expiry job releases seats, someone else books them, then payment arrives | `FAILED`, `refundRequired` |
| Payment confirms seats, expiry job runs before booking update | Job's `release` only frees `HELD` seats (ours are `BOOKED`) → no effect; booking update from `EXPIRED` succeeds |
| User cancels while confirm is in flight | Booking update matches 0 rows → seats cancelled, refund flagged (tested) |
| `PAYMENT_CAPTURED` redelivered (consumer crash before offset commit) | Second confirm sees `CONFIRMED` with the same paymentId → success, no second event |

---

## 9. Events (Kafka)

Topics, keys, payload fields and DLT naming are defined once in [docs/kafka-events.md](../../docs/kafka-events.md). Values are plain JSON strings (no Java type headers), keyed by `bookingRef`, so all events of one booking land on one partition.

### 9.1 Publishing: transactional outbox

Writing the DB row and then calling Kafka is a dual write: a crash between the two loses the event (or, the other way round, publishes a change that rolled back). Instead:

```text
BookingStateStore.markConfirmed(id, paymentId)          one DB transaction
  UPDATE bookings SET status='CONFIRMED' ... WHERE id=? AND status IN (...)
  rows > 0 ?  re-read the row  ->  INSERT booking_outbox (BOOKING_CONFIRMED, payload JSON, PENDING)
COMMIT

OutboxRelay (every 1 s, outside any transaction)
  SELECT due PENDING ids  ->  claim each: UPDATE ... SET locked_by=me, locked_until=now+30s
                                          WHERE id=? AND status='PENDING' AND lease free
  kafka.send("booking-events", key=bookingRef, payload).get(10 s)   (acks=all, idempotent producer)
    ok      -> UPDATE status='SENT'                      WHERE id=? AND locked_by=me
    failure -> attempts+1, next_attempt_at = now + 1s·2^(n-1) (max 5 min); DEAD after 30 attempts
```

| Transition | Event | Notable fields |
|---|---|---|
| `markConfirmed` | `BOOKING_CONFIRMED` | `paymentRef` |
| `markCancelled` | `BOOKING_CANCELLED` | `refundRequired`, `paymentRef` (if paid) |
| `markExpired` | `BOOKING_EXPIRED` | |
| `markFailed` | `BOOKING_FAILED` | `reason` (e.g. `SEATS_UNAVAILABLE`, `ABANDONED`) |
| payment can't be applied | `PAYMENT_REJECTED` | `paymentRef`, `reason`, `refundRequired=true` |

- Events are only written when the conditional UPDATE matched (`rows > 0`). Because each transition can win at most once, a random UUID `eventId` is enough; no duplicate state-change events are produced.
- The payload is built from the row re-read **after** the UPDATE in the same transaction (the bulk UPDATE clears the persistence context), so it carries the new status, `paymentId` and `failureReason`.
- `markPaymentPending`, seat-sync and refund bookkeeping updates emit nothing.
- Several instances can run the relay: the lease claim is a conditional UPDATE, so only one instance sends a row at a time. A crash after send but before `SENT` re-sends after the lease expires: delivery is **at-least-once**, consumers dedupe on `eventId`.

### 9.2 Consuming `payment-events` (group `booking-service`)

`PaymentEventListener`, per record (offset committed after the handler returns, `ack-mode: record`):

| Input / outcome | Action |
|---|---|
| `PAYMENT_CAPTURED`, confirm succeeds (incl. idempotent repeat) | Done; `BOOKING_CONFIRMED` comes from the outbox write in the transition |
| `PAYMENT_CAPTURED`, `RefundRequiredException` | Insert `PAYMENT_REJECTED` outbox row, `eventId = PAYMENT_REJECTED:<paymentRef>` (own transaction); unique-key violation on redelivery is ignored |
| Unknown booking (`ResourceNotFoundException`), unparseable JSON, missing fields (`INVALID_PAYMENT_EVENT`) | Not retryable → dead-letter immediately |
| Anything else (seat-service down, DB error) | Retried in place: 1 s, 2 s, 4 s … max 30 s, 6 retries → dead-letter |
| Any other `eventType` (e.g. `PAYMENT_REFUNDED`) | Ignored |

Dead-letter topic: `payment-events.booking-service.DLT` (`DefaultErrorHandler` + `DeadLetterPublishingRecoverer`, original headers and exception kept). A parked record can be replayed with `POST /internal/bookings/{ref}/confirm`, which runs the same idempotent confirm.

**Idempotency end to end:** confirm is idempotent per `paymentId`; the rejection `eventId` is deterministic and unique in `booking_outbox`; the outbox relay may re-send, and downstream consumers dedupe on `eventId`.

---

## 10. Background jobs

`BookingMaintenanceJobs` (every 30 s, batch of 100):

| Job | Selects | Does |
|---|---|---|
| `expireOverdue` | `PAYMENT_PENDING` with `expires_at <= now` | → `EXPIRED` (+ `RELEASE` intent), release seats |
| `failStaleInitiated` | `INITIATED` older than 2 min (creator crashed) | → `FAILED ABANDONED` (+ `RELEASE`), release seats |
| `retrySeatSync` | `seat_sync_action != NONE` | Re-execute release/cancel, clear flag on success |
| `requestPendingRefunds` | `refund_required AND refund_requested_at IS NULL AND payment_id IS NOT NULL` | Ask payment-service to refund a cancelled paid booking (idempotent there), then set `refund_requested_at` |

Safe on N instances without a distributed lock: transitions are conditional (one instance wins each), and seat-service calls are idempotent. Uses indexes `(status, expires_at)` and `(seat_sync_action)`.

---

## 11. Authorization and trust boundaries

| Endpoint | Who | Rule |
|---|---|---|
| `POST /api/bookings` | Any authenticated user | Quote must be theirs (pricing enforces) |
| `GET /api/bookings/{ref}`, `POST .../cancel` | Owner (admin can read) | Someone else's booking → **404** (no enumeration) |
| `GET /api/bookings/my` | Owner | Own bookings only |
| `/internal/bookings/**` | payment-service (`GET`), operators (confirm replay) | Not routed by the gateway; network boundary (mTLS in production) |
| `payment-events` consumer | payment-service (producer) | Trusted internal topic; amount is still checked against the booking total |

---

## 12. Database design

### `bookings`

| Column | Notes |
|---|---|
| `booking_ref` | PNR-style (`AQ` + 6 chars, no look-alike characters); also the seat hold reference |
| `user_id`, `idempotency_key`, `request_hash` | Idempotency (§6) |
| `flight_instance_id`, `airline_id`, `flight_number`, `departure_utc`, `cabin_class`, `fare_type`, `fare_id`, `quote_id` | Snapshot of what was booked |
| `currency`, `total_amount DECIMAL(14,2)` | From the quote, never from the client |
| `status`, `failure_reason`, `refund_required`, `payment_id` | Lifecycle |
| `seat_sync_action` | Pending seat-service obligation (§7.2) |
| `expires_at`, `confirmed_at`, `cancelled_at`, `created_at`, `updated_at`, `version` | Timing / audit |

| Index | Serves |
|---|---|
| `UNIQUE uk_booking_ref (booking_ref)` | Lookup by reference; collision retry |
| `UNIQUE uk_booking_user_idempotency_key (user_id, idempotency_key)` | Exactly-once creation |
| `idx_booking_status_expires (status, expires_at)` | Expiry job range scan |
| `idx_booking_user_created (user_id, created_at)` | "My bookings", newest first |
| `idx_booking_seat_sync (seat_sync_action)` | Retry job |

### `booking_passengers`

`first_name`, `last_name`, `date_of_birth`, `gender`, `passenger_type` (derived), `seat_instance_id`, `seat_number` — `UNIQUE (booking_id, seat_instance_id)`.

### `booking_outbox`

| Column | Notes |
|---|---|
| `event_id` | `UNIQUE`; UUID, or `PAYMENT_REJECTED:<paymentRef>` (dedupes rejections) |
| `booking_id`, `booking_ref` | `booking_ref` is the Kafka key |
| `event_type`, `payload` (TEXT JSON) | Payload is final at insert time; the relay sends it verbatim |
| `status` (`PENDING`/`SENT`/`DEAD`), `attempts`, `next_attempt_at`, `last_error` | Retry with backoff |
| `locked_by`, `locked_until` | Lease, so concurrent relays never send the same row at once |

Index `idx_booking_outbox_due (status, next_attempt_at)` serves the relay's poll. Enum columns are `VARCHAR`, not MySQL `ENUM`, so adding a value needs no table rebuild.

---

## 13. Low Level Design (LLD)

```text
com.airlinq.bookingservice
├── client/            PricingClient, FlightClient, SeatClient (+ dto/: QuoteResponse, SeatCommands, ...)
├── config/            FeignConfig (keeps downstream error codes), KafkaConfig (topic, retry + DLT), BookingProperties, Security
├── controller/        BookingController (public), InternalBookingController (payment view, confirm replay)
├── entity/            Booking, BookingPassenger, BookingOutboxEvent
├── enums/             BookingStatus, SeatSyncAction, PassengerType, Gender, BookingEventType, OutboxStatus
├── event/             BookingEvent, PaymentEvent (JSON contract), PaymentEventListener
├── exception/         DownstreamConflictException, IdempotencyKeyMismatchException, RefundRequiredException, ...
├── outbox/            BookingOutbox (writes rows), OutboxRelay (claim, send, retry), OutboxScheduler
├── repository/        BookingRepository (all conditional transitions), BookingOutboxRepository (lease claim)
├── scheduler/         BookingMaintenanceJobs
└── service/
    ├── BookingService / impl          create (saga), get, list, cancel
    ├── BookingConfirmationService / impl  confirm after payment, payment view
    ├── BookingStateStore              each transition + its outbox event in one short transaction
    ├── SeatSync                       execute + clear pending seat actions
    ├── PassengerRules, RequestFingerprint, BookingRefGenerator, BookingMapper
```

Design choices worth naming: **orchestrator** (saga), **state pattern via data** (transitions table in SQL `WHERE`), **command objects** for seat-service calls (`SeatCommands`), **single responsibility** split between creating (customer-facing) and confirming (payment-facing).

---

## 14. API contract

### 14.1 Public (through the gateway)

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/bookings` | Create; header `Idempotency-Key` required. `201` new, `200` + `Idempotent-Replayed: true` replay |
| `GET` | `/api/bookings/my?page=0&size=10` | Own bookings, newest first (max 50 per page) |
| `GET` | `/api/bookings/{bookingRef}` | Booking with passengers |
| `POST` | `/api/bookings/{bookingRef}/cancel` | Cancel (idempotent) |

```http
POST /api/bookings
Idempotency-Key: 7f3c2a1e-checkout-01
Content-Type: application/json

{
  "quoteId": "3f1c6a0e-8f7b-4a51-9d3e-0c2b7a9e4d11",
  "contactEmail": "asha@example.com",
  "contactPhone": "+919800000000",
  "passengers": [
    { "firstName": "Asha",  "lastName": "Rao", "dateOfBirth": "1990-04-02", "gender": "FEMALE", "seatInstanceId": 101 },
    { "firstName": "Kiran", "lastName": "Rao", "dateOfBirth": "2018-09-09", "gender": "MALE",   "seatInstanceId": 102 }
  ]
}
```

```json
201 Created
{
  "bookingRef": "AQ7K2M9P",
  "status": "PAYMENT_PENDING",
  "flightNumber": "AQ101",
  "cabinClass": "ECONOMY",
  "currency": "INR",
  "totalAmount": 9750.00,
  "passengers": [
    { "firstName": "Asha",  "lastName": "Rao", "passengerType": "ADULT", "seatNumber": "12A" },
    { "firstName": "Kiran", "lastName": "Rao", "passengerType": "CHILD", "seatNumber": "12B" }
  ],
  "expiresAt": "2026-12-07T10:25:00Z",
  "refundRequired": false
}
```

### 14.2 Internal (not routed by the gateway)

| Method | Path | Body | Result |
|---|---|---|---|
| `GET` | `/internal/bookings/{ref}` | — | `{bookingRef, userId, status, totalAmount, currency, expiresAt, paymentId, refundRequired}` |
| `POST` | `/internal/bookings/{ref}/confirm` | `{ "paymentId": "pay_ABC", "amount": 9750.00 }` | `200` booking, or `409` with `fieldErrors.refundRequired = "true"`. Manual replay of a dead-lettered `PAYMENT_CAPTURED`; payment-service uses the event |

### 14.3 Events

Consumes `payment-events` (`PAYMENT_CAPTURED`), produces `booking-events` (`BOOKING_CONFIRMED`, `BOOKING_CANCELLED`, `BOOKING_EXPIRED`, `BOOKING_FAILED`, `PAYMENT_REJECTED`). See §9 and [docs/kafka-events.md](../../docs/kafka-events.md).

```json
{"eventId":"PAYMENT_REJECTED:pay_1","eventType":"PAYMENT_REJECTED","occurredAt":"2026-12-13T14:58:08Z","bookingRef":"AQ7K2M9P",
 "userId":42,"contactEmail":"asha@example.com","flightNumber":"AQ101","departureUtc":"2027-01-12T03:30:00Z",
 "totalAmount":9750.00,"currency":"INR","passengerCount":2,"paymentRef":"pay_1","refundRequired":true,
 "reason":"BOOKING_NOT_CONFIRMABLE_CANCELLED"}
```

### 14.4 Gateway route

```yaml
- id: booking-service
  uri: lb://booking-service
  predicates:
    - Path=/api/bookings/**
# /internal/bookings/** intentionally not routed
```

---

## 15. Error codes

| HTTP | Code | When |
|---|---|---|
| 400 | `IDEMPOTENCY_KEY_REQUIRED`, `INVALID_IDEMPOTENCY_KEY` | Header missing / malformed |
| 400 | `VALIDATION_FAILED`, `MALFORMED_REQUEST` | Body invalid |
| 400 | `PASSENGER_COUNT_DOES_NOT_MATCH_QUOTE`, `DUPLICATE_SEAT_IN_REQUEST`, `SEAT_NOT_IN_QUOTED_CABIN` | Request inconsistent with quote/seat map |
| 400 | `INFANTS_NOT_SUPPORTED`, `AT_LEAST_ONE_ADULT_REQUIRED`, `INVALID_DATE_OF_BIRTH` | Passenger rules |
| 404 | `BOOKING_NOT_FOUND`, `QUOTE_NOT_FOUND`, `FLIGHT_INSTANCE_NOT_FOUND` | Missing or not yours |
| 409 | `SEATS_UNAVAILABLE` (+ per-seat details) | Seats taken; nothing held |
| 409 | `QUOTE_EXPIRED`, `FLIGHT_INSTANCE_NOT_SELLABLE`, `FLIGHT_ALREADY_DEPARTED` | Business state |
| 409 | `CANCELLATION_WINDOW_CLOSED`, `BOOKING_NOT_CANCELLABLE`, `BOOKING_CHANGED_CONCURRENTLY` | Cancel rules / race |
| 409 | `SEATS_LOST_AFTER_PAYMENT`, `ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT`, `AMOUNT_MISMATCH`, `BOOKING_NOT_CONFIRMABLE_<STATUS>` | Payment can't be applied → refund (also the `reason` of `PAYMENT_REJECTED`) |
| 422 | `IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST` | Same key, different body |
| 503 | `SEAT_SERVICE_UNAVAILABLE`, `PRICING_SERVICE_UNAVAILABLE`, `FLIGHT_SERVICE_UNAVAILABLE`, `DEPENDENCY_UNAVAILABLE` | Dependency down (booking marked FAILED and compensated where needed) |

---

## 16. Configuration

```yaml
server.port: 5003
spring.application.name: booking-service

booking:
  payment-window: 10m          # pay within this after seats are held
  max-passengers: 9
  stale-initiated-after: 2m    # INITIATED this long = creating request died
  cancellation-cutoff: 2h      # confirmed bookings cancellable until 2 h before departure
  jobs:
    enabled: true
    interval: 30s
    batch-size: 100
  outbox:
    enabled: true
    interval: 1s               # relay poll
    batch-size: 50
    max-attempts: 30           # then DEAD
    lease: 30s                 # claim; must exceed send-timeout
    send-timeout: 10s          # wait for the broker ack
    base-backoff: 1s           # 1s, 2s, 4s ... capped
    max-backoff: 5m

spring.kafka:
  bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:29092}
  producer: { acks: all, enable.idempotence: true, String key/value }
  consumer: { group-id: booking-service, auto-offset-reset: earliest, String key/value }
  listener: { ack-mode: record }

kafka.topics: { payment-events: payment-events, booking-events: booking-events }
```

`booking-events` (3 partitions) and `payment-events.booking-service.DLT` are declared as `NewTopic` beans.

Feign timeouts are 2 s connect / 3 s read per dependency: a slow dependency fails fast into the "unknown outcome" path instead of holding the user's request.

---

## 17. Testing

```bash
# with DB_PASSWORD set: runs the MySQL-backed saga tests (downstream services and KafkaTemplate mocked, no broker)
./mvnw -pl services/booking-service test
```

**25 tests, 0 failures.** Listener containers are not started in tests; the listener method is called directly with JSON strings.

| Test | Proves |
|---|---|
| `PassengerRulesTest` (3) | Type from age on travel date incl. 12th-birthday boundary; infants and impossible DOBs rejected; children can't travel alone |
| `createHoldsSeatsAndWaitsForPayment` | Happy path: amount from quote, ADULT/CHILD derived, hold uses bookingRef + userId |
| `retryWithSameKeyReturnsSameBookingAndHoldsOnce` | Replay returns the same booking; seat-service called once |
| `sameKeyWithDifferentBodyIsRejected` | Fingerprint catches key reuse → 422 |
| `twentyConcurrentDuplicateSubmissionsCreateExactlyOneBooking` | 20 threads, one key: 1 row, 1 `created`, 1 seat hold, every caller gets the same ref |
| `seatsTakenAtHoldTimeFailsBookingWithoutCompensation` | Definitive 409 → FAILED, no release call |
| `seatServiceTimeoutCompensatesWithReleaseAndRetriesUntilItWorks` | Unknown outcome → RELEASE intent persisted; first release fails; job retry succeeds and clears it |
| `paymentConfirmsBookingAndRetriesAreIdempotent` | Same paymentId twice OK; second payment → refund |
| `wrongAmountIsNeverConfirmed` | Amount mismatch → refund, seats untouched |
| `latePaymentAfterExpiryReHoldsFreeSeatsAndConfirms` | EXPIRED + HOLD_LOST → re-hold → CONFIRMED |
| `latePaymentWhenSeatsAreGoneFailsAndRequiresRefund` | Re-hold fails → FAILED, refundRequired |
| `cancellingConfirmedBookingFreesSeatsAndFlagsRefund` | CONFIRMED → CANCELLED, seats cancelled, refund flagged; cancel is idempotent |
| `refundRequestFailingDuringCancelIsRetriedByTheJob` | Refund request failure is retried by the job |
| `paymentForAlreadyCancelledBookingIsRejectedWithoutTouchingSeats` | Fast rejection, no seat calls |
| `userCancelLandingWhilePaymentConfirmIsInFlightGivesSeatsBackAndRequiresRefund` | The race in §8: seats cancelled, refund flagged, no pending action left |
| `bookingStuckInInitiatedIsFailedAndItsSeatsReleased` | Crash recovery job |
| `everyTransitionWritesExactlyOneMatchingOutboxEvent` | CONFIRMED / CANCELLED / EXPIRED / FAILED each write exactly one event with fresh fields (paymentRef, reason, ISO time) |
| `paymentCapturedEventConfirmsBookingOnceEvenWhenDeliveredTwice` | `PAYMENT_CAPTURED` ×2 → CONFIRMED, one `BOOKING_CONFIRMED` |
| `capturedPaymentForCancelledBookingIsRejectedOnceEvenWhenDeliveredTwice` | ×2 → one `PAYMENT_REJECTED:pay_1` with reason and `refundRequired` |
| `secondCapturedPaymentForAConfirmedBookingIsRejectedForRefund` | Booking stays on the first payment; the second gets one `PAYMENT_REJECTED` (`ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT`) |
| `otherPaymentEventsAreIgnoredAndUnknownBookingsAreNotRetried` | Unknown eventType/fields ignored; unknown booking and bad JSON throw non-retryable errors |
| `relayPublishesPendingEventsKeyedByBookingRefAndMarksThemSent` | Sent to `booking-events` with key = bookingRef, row `SENT` |
| `brokerFailureReschedulesEventInsteadOfMarkingItSent` | Broker failure → still `PENDING`, attempts+1, later `next_attempt_at`, error recorded |

---

## 18. Design trade-offs

| Trade-off | Reasoning |
|---|---|
| `/internal/**` trusts the network | Not routed by the gateway; service-to-service auth (mTLS) is a platform concern |
| A retried outbox row can be overtaken by a later event of the same booking | Only happens after a failed send; consumers key off `eventId`/`eventType`, not arrival order |
| `SENT` outbox rows are kept | Audit trail; small rows, purge by `created_at` if volume requires |
| Cancellation refund is all-or-nothing | Fare rules (refundable / change fee) are not modelled in pricing |
| Idempotency keys kept forever | One row per booking anyway; no TTL table at this scale |
| `ddl-auto: update` | Same as every service in the repo; no migration tool |
