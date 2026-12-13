# AirLinq — Payment Service (Razorpay, Webhooks, Transactional Outbox & Refunds)

> Port: **5010** · Database: **airlinq_payment_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Webhook: **public, HMAC-verified** · Kafka: **produces `payment-events`, consumes `booking-events`** · Internal API: **booking-service only**
>
> Closes the booking saga: captured money becomes a confirmed booking, or goes back as a refund. Event contract: [docs/kafka-events.md](../../docs/kafka-events.md).

Payment is where bugs cost real money. The service is built around three facts about payment providers:

1. **The browser can't be trusted.** Anyone can POST "payment succeeded". → Every success is verified with an **HMAC-SHA256 signature** (constant-time comparison).
2. **The browser may never come back.** The user pays and closes the tab. → The **webhook** is the source of truth; the browser callback is only a fast path. Both go through the same idempotent capture.
3. **Everything is delivered at-least-once.** Webhooks are retried, users double-click, Kafka redelivers. → **Idempotency at every step** plus a **transactional outbox** that publishes `PAYMENT_CAPTURED` / `PAYMENT_REFUNDED` to Kafka and runs refunds reliably, with backoff and a dead-letter state.

---

## Table of Contents

1. [Scope](#1-scope)
2. [Key design concepts](#2-key-design-concepts)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [End-to-end payment flow](#4-end-to-end-payment-flow)
5. [Signature verification](#5-signature-verification)
6. [Payment state machine and idempotent capture](#6-payment-state-machine-and-idempotent-capture)
7. [Webhooks: the source of truth](#7-webhooks-the-source-of-truth)
8. [Transactional outbox and Kafka](#8-transactional-outbox-and-kafka)
9. [Refunds](#9-refunds)
10. [Gateway abstraction and the fake gateway](#10-gateway-abstraction-and-the-fake-gateway)
11. [Security and trust boundaries](#11-security-and-trust-boundaries)
12. [Database design](#12-database-design)
13. [Low Level Design (LLD)](#13-low-level-design-lld)
14. [API contract](#14-api-contract)
15. [Error codes](#15-error-codes)
16. [Configuration](#16-configuration)
17. [Testing](#17-testing)

---

## 1. Scope

| Capability | Actor |
|---|---|
| Create a payment order for a booking (idempotent per booking) | Customer |
| Verify checkout result (signature) → capture → publish `PAYMENT_CAPTURED` | Customer's browser |
| Receive provider webhooks (captured / failed / refund processed) | Razorpay |
| Publish payment events reliably (outbox, retries, dead-letter) | System |
| Record the booking outcome from `booking-events` | System |
| Refund when booking rejects the money (`PAYMENT_REJECTED`), or when a paid booking is cancelled | System / booking-service |
| View own payments | Customer |

**Out of scope:** partial refunds and fare-rule penalties, multi-currency, settlement/reconciliation reports.

| Dependency | Call |
|---|---|
| booking-service (internal HTTP) | `GET /internal/bookings/{ref}` (amount, owner, deadline) |
| Kafka | produce `payment-events`, consume `booking-events` (group `payment-service`) |
| Razorpay | `POST /v1/orders`, `POST /v1/payments/{id}/refund`, webhooks to us |

| Consumer | Call |
|---|---|
| Customer / browser | `/api/payments/orders`, `/api/payments/verify`, `/api/payments/my`, `/api/payments/{ref}` |
| Razorpay | `POST /api/payments/webhook` |
| booking-service | `POST /internal/payments/refunds`; consumes `payment-events` |
| notification-service | consumes `payment-events` |

---

## 2. Key design concepts

| Concept | Where | Why it matters |
|---|---|---|
| **HMAC-SHA256 verification, constant-time** | `HmacSigner` | Forged "success" callbacks and timing attacks |
| **Webhook as source of truth** | `WebhookService` | Correct even if the browser never returns |
| **Idempotent consumer** | `processed_webhook_events` | At-least-once delivery from the provider |
| **Transactional outbox → Kafka** | `payment_outbox`, `OutboxRelay`, `PaymentEventPublisher` | No "money taken, booking never told" gap |
| **Idempotent Kafka consumer** | `BookingEventListener` | Redelivered `booking-events` change nothing twice |
| **Retry in place + dead-letter topic** | `KafkaConfig` (`DefaultErrorHandler`) | Poison messages don't block a partition |
| **Lease-based work claiming** | `OutboxEventRepository.tryClaim` | Many relay instances, each event processed by one |
| **Exponential backoff + dead-letter** | `OutboxRelay.backoff`, `DEAD` status | Transient vs permanent failures |
| **"At most one open order" via nullable unique column** | `open_order_key` | MySQL has no partial unique index |
| **Port/adapter for the provider** | `PaymentGateway`, `RazorpayGateway`, `FakeGateway` | Swap providers; run locally without an account |
| **Money in minor units** | `amount_minor` (paise) | Provider APIs take integers; no float rounding |

---

## 3. High Level Design (HLD)

```text
Browser ──/api/payments/orders──> API Gateway ──> Payment Service :5010 ──POST /v1/orders──────────> Razorpay
Browser <── order id + key id ──────────────────────────────┘                                          │
Browser ── Razorpay checkout (card/UPI) ──────────────────────────────────────────────────────────────>│
Browser ──/api/payments/verify {order, payment, signature}──> Payment Service  (fast path)              │
Razorpay ──/api/payments/webhook (HMAC signed, no JWT)──────> Payment Service  (source of truth) <──────┘
                                                                     │
                                                       payments + payment_outbox  (one transaction)
                                                                     │
                                OutboxRelay ──PAYMENT_CAPTURED / PAYMENT_REFUNDED──> Kafka payment-events ──> Booking, Notification
                                     │
                                     └──REFUND_PAYMENT──POST /v1/payments/{id}/refund──> Razorpay
Kafka booking-events ──BOOKING_CONFIRMED / PAYMENT_REJECTED──> BookingEventListener ──> payments (+ outbox REFUND_PAYMENT)
Booking Service ──/internal/payments/refunds (cancelled paid booking)──> Payment Service
```

---

## 4. End-to-end payment flow

```text
1. POST /api/payments/orders {bookingRef}
     - read booking (internal API): must be the caller's, PAYMENT_PENDING, deadline in the future
     - open order for this booking already? -> return it (double click / refresh)
     - Razorpay POST /orders {amount in paise, currency, receipt = bookingRef}
     - insert payment CREATED with open_order_key = bookingRef
2. Browser opens Razorpay checkout with {key id, order id, amount}
3. Customer pays. Razorpay returns {razorpay_order_id, razorpay_payment_id, razorpay_signature}
4. POST /api/payments/verify
     - HMAC_SHA256(order_id + "|" + payment_id, key_secret) == signature ?   no -> 400, nothing changes
     - ONE transaction: payment CREATED -> CAPTURED  +  outbox row PAYMENT_CAPTURED
     - publish now (fast path); response: CAPTURED, bookingOutcome PENDING
5. Razorpay webhook payment.captured (seconds later, maybe retried)
     - same capture: already CAPTURED with this payment id -> no-op
6. OutboxRelay -> Kafka payment-events, key bookingRef, PAYMENT_CAPTURED {paymentRef, userId, amount, currency}
     broker ack                  -> outbox DONE
     broker down / timeout       -> retry in 5s, 10s, 20s ... (max 12 attempts, then DEAD)
7. booking-service confirms seats + booking and publishes to booking-events:
     BOOKING_CONFIRMED {paymentRef}  -> bookingOutcome CONFIRMED
     PAYMENT_REJECTED  {paymentRef}  -> bookingOutcome REJECTED, outbox REFUND_PAYMENT -> Razorpay refund
                                        -> REFUNDED + outbox PAYMENT_REFUNDED -> payment-events
```

The amount always comes from booking-service (which took it from pricing's quote). The client never sends an amount.

---

## 5. Signature verification

| What | Formula | Secret |
|---|---|---|
| Checkout callback | `hex(HMAC_SHA256(order_id + "|" + payment_id))` | key secret |
| Webhook | `hex(HMAC_SHA256(raw request body))` | webhook secret |

- **Constant-time comparison** (`MessageDigest.isEqual`): `String.equals` stops at the first different character, so response timing would reveal how much of a forged signature is right.
- **Raw body for webhooks**: the controller takes `byte[]`. Parsing to JSON and re-serialising can reorder keys or change whitespace, and the HMAC would no longer match.
- **Blank secret never validates**: a missing `RAZORPAY_WEBHOOK_SECRET` can't turn into "everything is valid".
- Verified against the published HMAC-SHA256 test vector in `HmacSignerTest`.

---

## 6. Payment state machine and idempotent capture

```text
CREATED ──capture──> CAPTURED ──refund──> REFUND_PENDING ──refund.processed──> REFUNDED
   │  ^                  └──────────── refund processed instantly ─────────────────^
   │  └── retry on the same order after a decline
   └──payment.failed──> FAILED
```

```sql
UPDATE payments SET status='CAPTURED', gateway_payment_id=?, open_order_key=NULL, captured_at=?, version=version+1
 WHERE id=? AND status IN ('CREATED','FAILED')
```

- The checkout callback and the webhook race to capture. Exactly one UPDATE matches; the other sees the payment already `CAPTURED` with the **same** gateway payment id and treats it as success.
- `FAILED → CAPTURED` is allowed: on Razorpay a customer can retry on the same order after a declined card.
- A *different* successful payment on an already captured order is logged as `ORDER_ALREADY_CAPTURED` for reconciliation (it shouldn't happen with one order per booking).
- **One open order per booking**: `open_order_key` = booking ref until the payment is captured, `NULL` afterwards. A unique key on a nullable column gives "at most one non-null", which MySQL can't express as a partial index. Two concurrent "Pay" clicks: one insert wins; the other returns the winner's order.
- **A declined attempt keeps the order open.** `payment.failed` moves the payment to `FAILED` but leaves `open_order_key` set, so the retry reuses the same Razorpay order. Razorpay accepts only one successful payment per order, so a booking can't be charged twice through two orders (a late success on the first order and a success on a second one). If two captures still reached booking-service, it rejects the second (`ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT`) and it is refunded automatically.

---

## 7. Webhooks: the source of truth

| Event | Effect |
|---|---|
| `payment.captured` | Same capture as `/verify` (+ outbox `PAYMENT_CAPTURED`) |
| `payment.failed` | `CREATED → FAILED` with the provider's reason |
| `refund.processed` | `REFUND_PENDING → REFUNDED` (+ outbox `PAYMENT_REFUNDED`) |
| anything else | `200`, ignored |

Processing order:
1. Verify signature (else `400`; it isn't Razorpay).
2. Event id (`X-Razorpay-Event-Id`, or a hash of the body) already in `processed_webhook_events`? → `200` + `X-Duplicate-Event: true`.
3. Apply through the idempotent transitions above.
4. Record the event id **after** applying. If the process dies between 3 and 4, Razorpay redelivers and step 3 is a no-op. Recording first could lose an event forever.

Unknown orders still get `200` (logged): returning errors would only make Razorpay retry something we'll never recognise.

---

## 8. Transactional outbox and Kafka

### 8.1 The dual-write problem

| Approach | Failure |
|---|---|
| Update payment, then publish to Kafka | Crash/broker down after the commit → money captured, event never sent |
| Publish, then update payment | Publish succeeds, commit fails → booking confirmed for a payment we never recorded |
| Kafka transactions | Cover Kafka only; the MySQL write is still a separate commit |
| **Outbox (chosen)** | Payment state change + `payment_outbox` row in **one local transaction**; a relay publishes the row afterwards, retrying until the broker acks |

| Outbox event | Written with | Handler |
|---|---|---|
| `PAYMENT_CAPTURED` | `CREATED/FAILED → CAPTURED` | `PaymentCapturedHandler` → `payment-events` |
| `REFUND_PAYMENT` | `PAYMENT_REJECTED` consumed, or `POST /internal/payments/refunds` | `RefundPaymentHandler` → Razorpay refund |
| `PAYMENT_REFUNDED` | `CAPTURED/REFUND_PENDING → REFUNDED` (refund handler or `refund.processed` webhook) | `PaymentRefundedHandler` → `payment-events` |

Publishing waits for the broker ack (`acks=all`, idempotent producer, `send(...).get(10s)`); any failure is retryable. Events are keyed by `bookingRef`, so all events of a booking land on one partition in order. `eventId` is deterministic (`PAYMENT_CAPTURED:<paymentRef>`), so a re-publish after a lost ack is a duplicate consumers can drop.

### 8.2 Delivery with many instances: lease-based claiming

```text
ids   = SELECT id FROM payment_outbox WHERE status='PENDING' AND next_attempt_at <= now
                                      AND (locked_until IS NULL OR locked_until < now)
claim = UPDATE payment_outbox SET locked_by=:me, locked_until=now+30s WHERE id=:id AND <same conditions>   -- 1 row = mine
run handler (no transaction open: publishes to Kafka / calls Razorpay)
done  = UPDATE ... SET status='DONE' WHERE id=:id AND locked_by=:me
```

- Two instances that pick the same id both run the claim UPDATE; InnoDB lets only one match. Tested with **8 concurrent relays over 6 events: each published exactly once**.
- If an instance dies mid-delivery, its lease expires and another instance takes over.
- Why not `SELECT ... FOR UPDATE SKIP LOCKED`? It works on MySQL 8, but the row lock lasts until commit, so the transaction would stay open across the broker round trip or the Razorpay call. The lease keeps every transaction short.

### 8.3 Retries, backoff and dead letters

| Outcome | Classification | Action |
|---|---|---|
| Broker ack / refund accepted | success | `DONE` |
| Broker unavailable, send timeout, Razorpay 5xx/timeout | transient | retry after `5s × 2^(attempt-1)`, capped at 10 min |
| Non-retryable gateway error, payment not refundable | permanent (`PermanentFailure`) | `DEAD` immediately |
| 12th failed attempt | exhausted | `DEAD` (alert / manual replay) |

The producer's `max.block.ms` is 5 s, so a dead broker can't hold a request thread or the relay for the client's default 60 s.

**Fast path:** right after a capture or refund, the same thread tries to deliver the event (`deliverNow`). The relay only matters when something failed.

### 8.4 Consuming `booking-events`

`BookingEventListener` (group `payment-service`, per-record offset commit):

| eventType | Effect |
|---|---|
| `BOOKING_CONFIRMED` | `bookingOutcome = CONFIRMED` |
| `PAYMENT_REJECTED` | ONE transaction: `bookingOutcome = REJECTED` + outbox `REFUND_PAYMENT` (if absent); then `deliverNow` |
| anything else | ignored |

The payment is looked up by `paymentRef` and must belong to the event's `bookingRef`; otherwise the event is logged and skipped.

**Idempotent without a processed-events table:** both effects are state-based. Setting the same outcome twice is a no-op, and a redelivered `PAYMENT_REJECTED` finds the `REFUND_PAYMENT` row already there (unique `(payment_id, event_type)`), so the refund and the `PAYMENT_REFUNDED` event happen once.

**Failure handling** (`KafkaConfig`): `DefaultErrorHandler` retries in place with exponential backoff (1 s, 2 s, 4 s … max 30 s, 6 retries), then `DeadLetterPublishingRecoverer` sends the record to `booking-events.payment-service.DLT`. Unparseable JSON (`JacksonException`) skips the retries and goes straight to the DLT, so a poison message never blocks its partition.

---

## 9. Refunds

| Trigger | Path |
|---|---|
| Booking can't take the money (seats lost after expiry, cancelled during payment, amount mismatch, second payment) | booking-service publishes `PAYMENT_REJECTED` → `REJECTED` → outbox `REFUND_PAYMENT` |
| Customer cancels a confirmed booking | booking-service → `POST /internal/payments/refunds` (retried by its maintenance job until accepted) → outbox `REFUND_PAYMENT` |

**Never refund twice:**
1. `UNIQUE (payment_id, event_type)`: at most one refund event per payment, however many triggers fire.
2. The handler skips payments already `REFUND_PENDING` / `REFUNDED`.
3. If the refund call reached Razorpay but our response was lost, the retry gets "already fully refunded" from Razorpay, which the adapter treats as success.

**`PAYMENT_REFUNDED` exactly once in the outbox:** the `→ REFUNDED` UPDATE is conditional (`WHERE status IN ('CAPTURED','REFUND_PENDING')`) and the outbox row is inserted in the same transaction only if that UPDATE matched. Whichever path completes the refund first (instant refund in the handler, or the later `refund.processed` webhook) writes the event; the other matches 0 rows and writes nothing.

---

## 10. Gateway abstraction and the fake gateway

```text
PaymentGateway (port)
 ├── RazorpayGateway (payment.gateway=razorpay)  REST via RestClient, Basic auth key_id:key_secret, no SDK
 └── FakeGateway     (payment.gateway=fake, default locally)  same HMAC scheme, fixed public secrets
```

- **Razorpay test mode** (`rzp_test_...` keys) behaves like live mode without moving money. Set `PAYMENT_GATEWAY=razorpay`, `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`.
- **Fake gateway** lets the whole flow run from Postman with no account. `POST /api/payments/dev/checkout/{orderId}` plays the role of the browser checkout and returns a correctly signed `{orderId, paymentId, signature}`. That endpoint **only exists** when `payment.gateway=fake`, and a warning is logged at startup. Never deploy with `fake`.

---

## 11. Security and trust boundaries

| Path | Auth |
|---|---|
| `/api/payments/orders`, `/verify`, `/my`, `/{ref}` | Gateway JWT → `X-User-*`; payments are owner-scoped (others → 404) |
| `/api/payments/webhook` | **No JWT** (the gateway skips it); authenticated by HMAC signature |
| `/internal/payments/**` | booking-service only; not routed by the gateway |
| Secrets | Env vars only; the browser only ever receives the key **id** |

The gateway change for the webhook is one line in `JwtAuthenticationFilter`: exactly `/api/payments/webhook` skips JWT checks, nothing else.

---

## 12. Database design

### `payments`

| Column | Notes |
|---|---|
| `payment_ref` | Public id `PAY` + 12 chars; `paymentRef` in events |
| `booking_ref`, `user_id` | Owner scope |
| `amount DECIMAL(14,2)`, `amount_minor BIGINT`, `currency` | Copied from booking |
| `gateway`, `gateway_order_id`, `gateway_payment_id` | Provider ids |
| `open_order_key` | Booking ref until captured (also while FAILED), then NULL (§6) |
| `status`, `booking_outcome`, `failure_reason`, `refund_id` | Lifecycle |
| `captured_at`, `refunded_at`, `created_at`, `updated_at`, `version` | Audit |

Unique: `payment_ref`, `gateway_order_id`, `gateway_payment_id`, `open_order_key`. Indexes: `(booking_ref)`, `(user_id, created_at)`.

### `payment_outbox`

`payment_id`, `event_type`, `status`, `attempts`, `next_attempt_at`, `locked_by`, `locked_until`, `last_error`, timestamps. Unique `(payment_id, event_type)`; index `(status, next_attempt_at)` for the relay. `event_type` is `VARCHAR(30)`, not a MySQL `ENUM`, so new event types need no schema change (an older schema created with `ENUM` needs `ALTER TABLE payment_outbox MODIFY event_type VARCHAR(30) NOT NULL`; `ddl-auto: update` does not change column types).

### `processed_webhook_events`

`event_id` (PK), `event_type`, `received_at`.

---

## 13. Low Level Design (LLD)

```text
com.airlinq.paymentservice
├── client/            BookingClient (getBooking) + dto/BookingView
├── config/            KafkaConfig (payment-events topic, error handler + DLT), FeignConfig, PaymentProperties, Security
├── controller/        PaymentController, WebhookController (raw bytes), InternalPaymentController, DevCheckoutController (fake only)
├── entity/            Payment, OutboxEvent, ProcessedWebhookEvent
├── enums/             PaymentStatus, BookingOutcome, OutboxEventType, OutboxStatus
├── gateway/           PaymentGateway (port), RazorpayGateway, FakeGateway, HmacSigner, PaymentGatewayException
├── messaging/         PaymentEventPublisher, BookingEventListener, event/PaymentEvent, event/BookingEvent
├── outbox/            OutboxRelay (claim/lease/backoff/dead-letter), OutboxScheduler, OutboxHandler (strategy) ->
│                      PaymentCapturedHandler, PaymentRefundedHandler, RefundPaymentHandler, PermanentFailure
├── repository/        PaymentRepository (conditional transitions), OutboxEventRepository (claim/complete), ...
└── service/           PaymentService/impl (orders, verify, capture, refunds), WebhookService, PaymentStateStore
```

Patterns: **port/adapter** (gateway), **strategy** (outbox handlers per event type), **transactional outbox**, **idempotent consumer** (webhooks, `booking-events`), **competing consumers with leases** (relay), **dead-letter topic**.

---

## 14. API contract

### 14.1 Public (through the gateway, JWT)

| Method | Path | Body | Result |
|---|---|---|---|
| `POST` | `/api/payments/orders` | `{ "bookingRef": "AQ7K2M9P" }` | `201 {paymentRef, gatewayKeyId, gatewayOrderId, amount, amountMinor, currency, status}` |
| `POST` | `/api/payments/verify` | `{ razorpayOrderId, razorpayPaymentId, razorpaySignature }` | `200 {status: CAPTURED, bookingOutcome: PENDING, ...}` (outcome arrives asynchronously via `booking-events`) |
| `GET` | `/api/payments/my?page=0&size=10` | — | Own payments |
| `GET` | `/api/payments/{paymentRef}` | — | One payment |
| `POST` | `/api/payments/dev/checkout/{gatewayOrderId}` | — | **fake gateway only**: signed checkout result |

### 14.2 Webhook (through the gateway, no JWT)

`POST /api/payments/webhook` with headers `X-Razorpay-Signature`, `X-Razorpay-Event-Id`. Configure this URL in the Razorpay dashboard (test mode), events: `payment.captured`, `payment.failed`, `refund.processed`.

### 14.3 Internal (booking-service)

`POST /internal/payments/refunds` `{ "bookingRef": "AQ7K2M9P", "paymentRef": "PAYAB12CD34EF56" }` → `202`. Idempotent.

### 14.4 Events

| Topic | Direction | Event types |
|---|---|---|
| `payment-events` (3 partitions, key `bookingRef`) | produce | `PAYMENT_CAPTURED`, `PAYMENT_REFUNDED` |
| `booking-events` | consume | `BOOKING_CONFIRMED`, `PAYMENT_REJECTED` (others ignored) |

Payloads and field rules: [docs/kafka-events.md](../../docs/kafka-events.md).

### 14.5 Gateway route

```yaml
- id: payment-service
  uri: lb://payment-service
  predicates:
    - Path=/api/payments/**
```

---

## 15. Error codes

| HTTP | Code | When |
|---|---|---|
| 400 | `INVALID_PAYMENT_SIGNATURE`, `INVALID_WEBHOOK_SIGNATURE` | HMAC mismatch |
| 400 | `VALIDATION_FAILED`, `MALFORMED_REQUEST`, `INVALID_PAGE_REQUEST` | Bad input |
| 404 | `BOOKING_NOT_FOUND`, `PAYMENT_NOT_FOUND` | Missing or not yours |
| 409 | `BOOKING_NOT_PAYABLE_<STATUS>`, `BOOKING_PAYMENT_WINDOW_CLOSED` | Booking not awaiting payment |
| 409 | `ORDER_ALREADY_CAPTURED`, `PAYMENT_NOT_REFUNDABLE_<STATUS>` | State conflicts |
| 502 | `RAZORPAY_ERROR_<status>` | Provider rejected the request |
| 503 | `PAYMENT_GATEWAY_NOT_CONFIGURED`, `RAZORPAY_UNREACHABLE`, `BOOKING_SERVICE_UNAVAILABLE` | Dependency down / not configured |

Outbox `last_error` values: `PAYMENT_EVENT_PUBLISH_FAILED: <cause>`, `NOT_REFUNDABLE_<STATUS>`, `MAX_ATTEMPTS: <cause>`. If Kafka is down at capture time, `/verify` still returns **200 CAPTURED**; the money is safe and the outbox publishes once the broker is back.

---

## 16. Configuration

```yaml
server.port: 5010
payment:
  gateway: ${PAYMENT_GATEWAY:fake}          # razorpay | fake
  razorpay:
    key-id: ${RAZORPAY_KEY_ID:}
    key-secret: ${RAZORPAY_KEY_SECRET:}
    webhook-secret: ${RAZORPAY_WEBHOOK_SECRET:}
  outbox:
    interval: 5s
    batch-size: 20
    max-attempts: 12
    lease: 30s
    base-backoff: 5s
    max-backoff: 10m
spring.kafka:
  bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:29092}
  producer: {acks: all, enable.idempotence: true, max.block.ms: 5000, String key/value}
  consumer: {group-id: payment-service, auto-offset-reset: earliest, String key/value}
  listener.ack-mode: record
kafka.topics: {payment-events: payment-events, booking-events: booking-events}
```

Put the Razorpay values in the git-ignored `.env`; never in `application.yml`.

---

## 17. Testing

`PaymentFlowTest` runs against MySQL (when `DB_PASSWORD` is set) with the `KafkaTemplate` mocked and listeners not started; booking events are fed by calling the listener with JSON strings.

| Test | Proves |
|---|---|
| `HmacSignerTest` (2) | Published HMAC-SHA256 vector; checkout signature format; wrong secret / tampered message / blank secret rejected |
| `openOrderIsReusedForTheSameBooking` | One gateway order per booking; amount in paise |
| `cannotPaySomeoneElsesBookingOrOneThatIsNotAwaitingPayment` | Ownership + booking state checks |
| `forgedSignatureIsRejectedAndNothingChanges` | No capture, no outbox row, nothing published |
| `verifiedPaymentIsCapturedAndBookingConfirmed` | Capture → outbox DONE; `BOOKING_CONFIRMED` (twice) → outcome CONFIRMED |
| `capturePublishesExactlyOnePaymentCapturedEvent` | One `PAYMENT_CAPTURED`, key `bookingRef`, contract fields |
| `checkoutCallbackAndWebhookForTheSamePaymentCaptureOnlyOnce` | verify + webhook + redelivered webhook → 1 outbox row, 1 event |
| `webhookAloneCapturesWhenTheUserClosedTheTab` | Source of truth without the browser |
| `webhookWithBadSignatureIsRejected` | Forged webhook |
| `declinedAttemptThenSuccessfulRetryOnTheSameOrder` | After a decline the retry reuses the same order (one gateway order, one payment row), then FAILED → CAPTURED with one `PAYMENT_CAPTURED` |
| `brokerDownIsRetriedWithBackoffThenPublished` | Captured despite broker failure; row rescheduled (not DEAD); relay publishes later |
| `bookingRejectsThePaymentSoItIsRefundedExactlyOnce` | `PAYMENT_REJECTED` → REJECTED, refunded once, one `PAYMENT_REFUNDED` with `refundId`; later refund request is a no-op |
| `redeliveredPaymentRejectedRefundsOnlyOnce` | Same event twice → one refund, one `PAYMENT_REFUNDED` |
| `refundCompletedLaterByWebhookPublishesPaymentRefundedOnce` | REFUND_PENDING → `refund.processed` (twice) → one `PAYMENT_REFUNDED` |
| `unrelatedOrMismatchedBookingEventsAreIgnored` | Other event types, wrong booking, unknown payment ignored; bad JSON throws (→ DLT) |
| `manyRelayInstancesDeliverEachEventExactlyOnce` | 8 concurrent relays, 6 events: each published exactly once |
