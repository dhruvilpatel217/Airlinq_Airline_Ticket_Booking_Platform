# AirLinq — Booking Service (Orchestrated Saga, Idempotency & Booking Lifecycle)

> Port: **5003** · Database: **airlinq_booking_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Internal API: **payment-service only**
>
> Build this **after** Pricing and Seat Service. **Before** Payment Service, which calls this service's internal confirm endpoint.

Booking is where the platform stops being a set of independent services and becomes a **distributed transaction**: one booking touches pricing (the price), flight-ops (the flight), seat-service (the inventory) and, next, payment-service (the money). There is no shared database and no 2-phase commit, so every step can fail independently, and the service has to stay correct anyway.

This service is the **saga orchestrator**. It answers the questions an SDE-2 interviewer will ask about any booking/checkout system:

- What if the user double-clicks "Book"? → **Idempotency key** (+ request fingerprint), proven with 20 concurrent duplicates.
- What if seat-service times out after holding the seats? → **Compensation** (release), with the intent persisted first.
- What if the compensation call also fails? → A **persisted pending action** retried by a background job until done.
- What if payment arrives after the booking expired? → **Re-hold** the seats if they're still free, otherwise **refund**.
- What if the user cancels while the payment is being confirmed? → Conditional state transitions detect it; the seats are given back and a refund is flagged.
- What if the service crashes mid-saga? → A recovery job fails stuck bookings and releases their seats.

---

## Table of Contents

1. [Scope](#1-scope)
2. [What's new compared to the previous services](#2-whats-new-compared-to-the-previous-services)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [The saga step by step](#4-the-saga-step-by-step)
5. [Booking state machine](#5-booking-state-machine)
6. [Idempotency](#6-idempotency)
7. [Failure handling and compensation](#7-failure-handling-and-compensation)
8. [Payment confirmation and race conditions](#8-payment-confirmation-and-race-conditions)
9. [Background jobs](#9-background-jobs)
10. [Authorization and trust boundaries](#10-authorization-and-trust-boundaries)
11. [Database design](#11-database-design)
12. [Low Level Design (LLD)](#12-low-level-design-lld)
13. [API contract](#13-api-contract)
14. [Error codes](#14-error-codes)
15. [Configuration](#15-configuration)
16. [Testing](#16-testing)
17. [Interview talking points](#17-interview-talking-points)
18. [Known limitations and next steps](#18-known-limitations-and-next-steps)

---

## 1. Scope

**In scope**

| Capability | Actor |
|---|---|
| Create booking from a price quote + passengers + chosen seats | Customer |
| View own booking, list own bookings | Customer (admin can view any) |
| Cancel (before payment, or confirmed bookings until 2 h before departure) | Customer |
| Confirm booking after payment (incl. late payment) | payment-service (internal) |
| Expire unpaid bookings, recover stuck sagas, retry seat-service calls | System jobs |

**Out of scope:** charging money and refunds (payment-service; this service only flags `refundRequired`), tickets/boarding passes, notifications, infants on lap.

**Dependencies**

| Service | Call | Why |
|---|---|---|
| pricing-service | `GET /api/pricing/quotes/{quoteId}` | The frozen price, cabin, fare and passenger count |
| flight-ops-service | `GET /api/flight-instance/{id}` | Still sellable? Departure time (passenger ages, cancellation window) |
| seat-service | `GET /api/seat-instances/flight-instance/{id}?cabinClass=` | Seats belong to the quoted cabin and look free |
| seat-service (internal) | `hold`, `confirm`, `release`, `cancel` | The inventory saga steps |

**Consumer:** payment-service → `GET /internal/bookings/{ref}`, `POST /internal/bookings/{ref}/confirm`.

---

## 2. What's new compared to the previous services

| Concept | Where | Why it matters |
|---|---|---|
| **Orchestrated saga** | `BookingServiceImpl`, `BookingConfirmationServiceImpl` | Multi-service workflow without distributed transactions |
| **Idempotency key + request fingerprint** | `POST /api/bookings`, `RequestFingerprint` | Double-clicks and client retries never create two bookings |
| **Compensating actions** | release on unknown hold outcome, cancel on dead-booking payment | Undo remote side effects |
| **Persisted pending action ("outbox-lite")** | `seat_sync_action` column, `SeatSync` | Intent survives crashes; retried until done |
| **Distinguishing "no" from "unknown"** | `FeignConfig` keeps downstream error codes | 409 = definitive (no undo), timeout/5xx = unknown (undo) |
| **State machine via conditional UPDATEs** | `BookingRepository` | Payment vs expiry vs cancel races have exactly one winner |
| **Recovery jobs** | `BookingMaintenanceJobs` | The saga finishes even if the request that started it died |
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
Payment Service :5010 ──/internal/bookings/{ref}/confirm (not via gateway)─────┘
                                              │
                                              v
                                   MySQL airlinq_booking_db
                                   (bookings, booking_passengers)
```

### Why orchestration, not choreography?

| | Orchestration (chosen) | Choreography (events) |
|---|---|---|
| Flow visible in | One class | Spread across services' event handlers |
| Adding a step | Edit the orchestrator | New events + subscribers |
| Debugging a stuck booking | Read one row (`status`, `seat_sync_action`, `failure_reason`) | Correlate events across services |
| Coupling | Orchestrator knows the participants | Looser |

For a checkout with 4 participants and strict ordering (price → seats → money), orchestration is simpler to reason about and to explain. Choreography (Kafka events) fits the *post-confirmation* fan-out (notifications, loyalty points), which is the roadmap's optional step.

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
 5. Customer pays ──> payment-service ──> POST /internal/bookings/{ref}/confirm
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

**Concurrent duplicates:** 20 identical requests arrive together. All pass step 1 (nothing stored yet), all validate, all try to INSERT. InnoDB lets one insert through; the others block on the unique index until it commits, then get a duplicate-key error, re-read the winner and **replay it**. Result: 1 booking, 1 seat hold, 20 identical responses (1 × `201`, 19 × `200 Idempotent-Replayed`). This is tested (§16).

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

`POST /internal/bookings/{ref}/confirm { paymentId, amount }`, called by payment-service:

```text
already CONFIRMED with this paymentId  → return it (idempotent)
already CONFIRMED with another payment → 409 ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT (refund the 2nd)
not PAYMENT_PENDING / EXPIRED          → 409 BOOKING_NOT_CONFIRMABLE_<status> (refund)
amount ≠ booking total                 → 409 AMOUNT_MISMATCH (refund)

1. seat-service confirm (HELD → BOOKED)
     HOLD_LOST? (hold expired and was released) → re-hold with the same ref, then confirm
     re-hold says SEATS_UNAVAILABLE           → FAILED, refundRequired, 409 SEATS_LOST_AFTER_PAYMENT
2. UPDATE ... SET CONFIRMED WHERE status IN (PAYMENT_PENDING, EXPIRED)
     0 rows? re-read:
       CONFIRMED by this payment → idempotent success (concurrent duplicate confirm)
       CANCELLED meanwhile       → seats are BOOKED for a dead booking: CANCEL them, refundRequired, 409
```

**Why seats first, booking second?** If the booking were marked `CONFIRMED` first and the seat confirm then failed, a confirmed booking would have no seat. Confirming seats first means the worst case is "seats booked, booking not confirmed", which step 2's fallback repairs (cancel the seats, refund).

| Interleaving | Outcome |
|---|---|
| Expiry job releases seats, then late payment arrives | Re-hold succeeds (seats still free) → `CONFIRMED` |
| Expiry job releases seats, someone else books them, then payment arrives | `FAILED`, `refundRequired` |
| Payment confirms seats, expiry job runs before booking update | Job's `release` only frees `HELD` seats (ours are `BOOKED`) → no effect; booking update from `EXPIRED` succeeds |
| User cancels while confirm is in flight | Booking update matches 0 rows → seats cancelled, refund flagged (tested) |
| Webhook and client both trigger confirm | One wins the update; the other re-reads `CONFIRMED` with the same paymentId → success |

---

## 9. Background jobs

`BookingMaintenanceJobs` (every 30 s, batch of 100):

| Job | Selects | Does |
|---|---|---|
| `expireOverdue` | `PAYMENT_PENDING` with `expires_at <= now` | → `EXPIRED` (+ `RELEASE` intent), release seats |
| `failStaleInitiated` | `INITIATED` older than 2 min (creator crashed) | → `FAILED ABANDONED` (+ `RELEASE`), release seats |
| `retrySeatSync` | `seat_sync_action != NONE` | Re-execute release/cancel, clear flag on success |
| `requestPendingRefunds` | `refund_required AND refund_requested_at IS NULL AND payment_id IS NOT NULL` | Ask payment-service to refund a cancelled paid booking (idempotent there), then set `refund_requested_at` |

Safe on N instances without a distributed lock: transitions are conditional (one instance wins each), and seat-service calls are idempotent. Uses indexes `(status, expires_at)` and `(seat_sync_action)`.

---

## 10. Authorization and trust boundaries

| Endpoint | Who | Rule |
|---|---|---|
| `POST /api/bookings` | Any authenticated user | Quote must be theirs (pricing enforces) |
| `GET /api/bookings/{ref}`, `POST .../cancel` | Owner (admin can read) | Someone else's booking → **404** (no enumeration) |
| `GET /api/bookings/my` | Owner | Own bookings only |
| `/internal/bookings/**` | payment-service | Not routed by the gateway; network boundary (mTLS in production) |

---

## 11. Database design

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

---

## 12. Low Level Design (LLD)

```text
com.airlinq.bookingservice
├── client/            PricingClient, FlightClient, SeatClient (+ dto/: QuoteResponse, SeatCommands, ...)
├── config/            FeignConfig (keeps downstream error codes), BookingProperties, Security, header auth
├── controller/        BookingController (public), InternalBookingController (payment-service)
├── entity/            Booking, BookingPassenger
├── enums/             BookingStatus, SeatSyncAction, PassengerType, Gender
├── exception/         DownstreamConflictException, IdempotencyKeyMismatchException, RefundRequiredException, ...
├── repository/        BookingRepository (all conditional transitions)
├── scheduler/         BookingMaintenanceJobs
└── service/
    ├── BookingService / impl          create (saga), get, list, cancel
    ├── BookingConfirmationService / impl  confirm after payment, payment view
    ├── BookingStateStore              each transition in its own short transaction
    ├── SeatSync                       execute + clear pending seat actions
    ├── PassengerRules, RequestFingerprint, BookingRefGenerator, BookingMapper
```

Design choices worth naming: **orchestrator** (saga), **state pattern via data** (transitions table in SQL `WHERE`), **command objects** for seat-service calls (`SeatCommands`), **single responsibility** split between creating (customer-facing) and confirming (payment-facing).

---

## 13. API contract

### 13.1 Public (through the gateway)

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

### 13.2 Internal (payment-service; not routed by the gateway)

| Method | Path | Body | Result |
|---|---|---|---|
| `GET` | `/internal/bookings/{ref}` | — | `{bookingRef, userId, status, totalAmount, currency, expiresAt, paymentId, refundRequired}` |
| `POST` | `/internal/bookings/{ref}/confirm` | `{ "paymentId": "pay_ABC", "amount": 9750.00 }` | `200` booking, or `409` with `fieldErrors.refundRequired = "true"` |

### 13.3 Gateway route

```yaml
- id: booking-service
  uri: lb://booking-service
  predicates:
    - Path=/api/bookings/**
# /internal/bookings/** intentionally not routed
```

---

## 14. Error codes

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
| 409 | `SEATS_LOST_AFTER_PAYMENT`, `ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT`, `AMOUNT_MISMATCH`, `BOOKING_NOT_CONFIRMABLE_<STATUS>` | Payment can't be applied → refund |
| 422 | `IDEMPOTENCY_KEY_REUSED_WITH_DIFFERENT_REQUEST` | Same key, different body |
| 503 | `SEAT_SERVICE_UNAVAILABLE`, `PRICING_SERVICE_UNAVAILABLE`, `FLIGHT_SERVICE_UNAVAILABLE`, `DEPENDENCY_UNAVAILABLE` | Dependency down (booking marked FAILED and compensated where needed) |

---

## 15. Configuration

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
```

Feign timeouts are 2 s connect / 3 s read per dependency: a slow dependency fails fast into the "unknown outcome" path instead of holding the user's request.

---

## 16. Testing

```bash
# with DB_PASSWORD set: runs the MySQL-backed saga tests (downstream services mocked)
./mvnw -pl services/booking-service test
```

**18 tests, 0 failures**, stable over repeated runs (includes `refundRequestFailingDuringCancelIsRetriedByTheJob`).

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
| `paymentForAlreadyCancelledBookingIsRejectedWithoutTouchingSeats` | Fast rejection, no seat calls |
| `userCancelLandingWhilePaymentConfirmIsInFlightGivesSeatsBackAndRequiresRefund` | The race in §8: seats cancelled, refund flagged, no pending action left |
| `bookingStuckInInitiatedIsFailedAndItsSeatsReleased` | Crash recovery job |

**Manual end-to-end (Postman, everything running):** quote (pricing) → seat map (seat) → `POST /api/bookings` with `Idempotency-Key` → resend same → `200 Idempotent-Replayed` → `GET /api/bookings/{ref}` → cancel → seat-service shows the seats `AVAILABLE` again.

---

## 17. Interview talking points

- **"Design checkout for an airline / ticketing system."** Walk §3–§5: orchestrated saga, states, why no 2PC.
- **"User double-clicks Pay/Book."** Idempotency key + unique constraint + fingerprint; insert before side effects; 20-thread proof (§6).
- **"Seat-service timed out. Did the hold happen?"** Unknown ≠ no; compensate with an idempotent release; intent persisted first (§7).
- **"Your compensation call failed too."** Pending action column + retry job; TTL as last defence (§7.2).
- **"Payment succeeded after the booking expired."** Re-hold or refund; table of interleavings (§8).
- **"Why confirm seats before the booking?"** Failure ordering: prefer the repairable inconsistency (§8).
- **"How do jobs run on 3 instances?"** Conditional transitions + idempotent calls instead of a distributed lock (§9).
- **"Can the client change the price?"** No: price comes from a server-side quote lookup (§4).

---

## 18. Known limitations and next steps

| Limitation | Next step |
|---|---|
| Refunds | Done with payment-service: 409 responses are refunded by payment-service itself; cancelled paid bookings are pushed via `POST /internal/payments/refunds` (`RefundRequester` + retry job) |
| `/internal/**` trusts the network | mTLS or signed service tokens |
| No notification on confirm/cancel | Publish `BookingConfirmed` / `BookingCancelled` (Kafka, optional roadmap step) |
| Cancellation refund is all-or-nothing | Fare rules (refundable / change fee) from pricing |
| Idempotency keys kept forever | Archive/TTL policy if volume requires |
| `ddl-auto: update` | Flyway migrations (platform-wide) |
