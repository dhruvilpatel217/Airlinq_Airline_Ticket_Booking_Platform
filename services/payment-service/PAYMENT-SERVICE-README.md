# AirLinq — Payment Service (Razorpay, Webhooks, Transactional Outbox & Refunds)

> Port: **5010** · Database: **airlinq_payment_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Webhook: **public, HMAC-verified** · Internal API: **booking-service only**
>
> Build this **last** among the core services: it closes the booking saga by turning captured money into a confirmed booking, or back into a refund.

Payment is where bugs cost real money. The service is built around three facts about payment providers:

1. **The browser can't be trusted.** Anyone can POST "payment succeeded". → Every success is verified with an **HMAC-SHA256 signature** (constant-time comparison).
2. **The browser may never come back.** The user pays and closes the tab. → The **webhook** is the source of truth; the browser callback is only a fast path. Both go through the same idempotent capture.
3. **Everything is delivered at-least-once.** Webhooks are retried, users double-click, services time out. → **Idempotency at every step** plus a **transactional outbox** that delivers "confirm booking" / "refund" reliably, with backoff and a dead-letter state.

---

## Table of Contents

1. [Scope](#1-scope)
2. [What's new compared to the previous services](#2-whats-new-compared-to-the-previous-services)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [End-to-end payment flow](#4-end-to-end-payment-flow)
5. [Signature verification](#5-signature-verification)
6. [Payment state machine and idempotent capture](#6-payment-state-machine-and-idempotent-capture)
7. [Webhooks: the source of truth](#7-webhooks-the-source-of-truth)
8. [Transactional outbox](#8-transactional-outbox)
9. [Refunds](#9-refunds)
10. [Gateway abstraction and the fake gateway](#10-gateway-abstraction-and-the-fake-gateway)
11. [Security and trust boundaries](#11-security-and-trust-boundaries)
12. [Database design](#12-database-design)
13. [Low Level Design (LLD)](#13-low-level-design-lld)
14. [API contract](#14-api-contract)
15. [Error codes](#15-error-codes)
16. [Configuration](#16-configuration)
17. [Testing](#17-testing)
18. [Interview talking points](#18-interview-talking-points)
19. [Known limitations and next steps](#19-known-limitations-and-next-steps)

---

## 1. Scope

| Capability | Actor |
|---|---|
| Create a payment order for a booking (idempotent per booking) | Customer |
| Verify checkout result (signature) → capture → confirm booking | Customer's browser |
| Receive provider webhooks (captured / failed / refund processed) | Razorpay |
| Deliver "confirm booking" reliably (outbox, retries, dead-letter) | System |
| Refund when booking rejects the money, or when a paid booking is cancelled | System / booking-service |
| View own payments | Customer |

**Out of scope:** partial refunds and fare-rule penalties, multi-currency, settlement/reconciliation reports (see §19).

| Dependency | Call |
|---|---|
| booking-service (internal) | `GET /internal/bookings/{ref}` (amount, owner, deadline), `POST /internal/bookings/{ref}/confirm` |
| Razorpay | `POST /v1/orders`, `POST /v1/payments/{id}/refund`, webhooks to us |

| Consumer | Call |
|---|---|
| Customer / browser | `/api/payments/orders`, `/api/payments/verify`, `/api/payments/my`, `/api/payments/{ref}` |
| Razorpay | `POST /api/payments/webhook` |
| booking-service | `POST /internal/payments/refunds` |

---

## 2. What's new compared to the previous services

| Concept | Where | Why it matters |
|---|---|---|
| **HMAC-SHA256 verification, constant-time** | `HmacSigner` | Forged "success" callbacks and timing attacks |
| **Webhook as source of truth** | `WebhookService` | Correct even if the browser never returns |
| **Idempotent consumer** | `processed_webhook_events` | At-least-once delivery from the provider |
| **Transactional outbox** | `payment_outbox`, `OutboxRelay` | No "money taken, booking never told" gap |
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
                                                    OutboxRelay ──/internal/bookings/{ref}/confirm──> Booking Service
                                                                     │ (409 refundRequired)
                                                                     └──POST /v1/payments/{id}/refund──> Razorpay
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
     - ONE transaction: payment CREATED -> CAPTURED  +  outbox row CONFIRM_BOOKING
     - try to deliver now (fast path)
5. Razorpay webhook payment.captured (seconds later, maybe retried)
     - same capture: already CAPTURED with this payment id -> no-op
6. OutboxRelay -> booking-service confirm {paymentId: PAY..., amount}
     200                         -> bookingOutcome CONFIRMED
     409 refundRequired=true     -> bookingOutcome REJECTED, outbox REFUND_PAYMENT -> Razorpay refund
     5xx / timeout               -> retry in 5s, 10s, 20s ... (max 12 attempts, then DEAD)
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
- **One open order per booking**: `open_order_key` = booking ref while `CREATED`, `NULL` afterwards. A unique key on a nullable column gives "at most one non-null", which MySQL can't express as a partial index. Two concurrent "Pay" clicks: one insert wins; the other returns the winner's order.

---

## 7. Webhooks: the source of truth

| Event | Effect |
|---|---|
| `payment.captured` | Same capture as `/verify` (+ outbox `CONFIRM_BOOKING`) |
| `payment.failed` | `CREATED → FAILED` with the provider's reason |
| `refund.processed` | `REFUND_PENDING → REFUNDED` |
| anything else | `200`, ignored |

Processing order:
1. Verify signature (else `400`; it isn't Razorpay).
2. Event id (`X-Razorpay-Event-Id`, or a hash of the body) already in `processed_webhook_events`? → `200` + `X-Duplicate-Event: true`.
3. Apply through the idempotent transitions above.
4. Record the event id **after** applying. If the process dies between 3 and 4, Razorpay redelivers and step 3 is a no-op. Recording first could lose an event forever.

Unknown orders still get `200` (logged): returning errors would only make Razorpay retry something we'll never recognise.

---

## 8. Transactional outbox

### 8.1 The dual-write problem

| Approach | Failure |
|---|---|
| Update payment, then call booking-service | Crash/timeout after the commit → money captured, booking never confirmed |
| Call booking-service, then update payment | Call succeeds, commit fails → booking confirmed, payment not recorded |
| Distributed transaction (2PC) | Booking-service and Razorpay don't take part; blocks on coordinator failure |
| **Outbox (chosen)** | Payment state change + `payment_outbox` row in **one local transaction**; a relay delivers the row afterwards, retrying until done |

### 8.2 Delivery with many instances: lease-based claiming

```text
ids   = SELECT id FROM payment_outbox WHERE status='PENDING' AND next_attempt_at <= now
                                      AND (locked_until IS NULL OR locked_until < now)
claim = UPDATE payment_outbox SET locked_by=:me, locked_until=now+30s WHERE id=:id AND <same conditions>   -- 1 row = mine
run handler (no transaction open, calls other services)
done  = UPDATE ... SET status='DONE' WHERE id=:id AND locked_by=:me
```

- Two instances that pick the same id both run the claim UPDATE; InnoDB lets only one match. Tested with **8 concurrent relays over 6 events: each delivered exactly once**.
- If an instance dies mid-delivery, its lease expires and another instance takes over.
- Why not `SELECT ... FOR UPDATE SKIP LOCKED`? It works on MySQL 8, but the row lock lasts until commit, so the transaction would stay open across the HTTP call to booking-service. The lease keeps every transaction short.

### 8.3 Retries, backoff and dead letters

| Outcome | Classification | Action |
|---|---|---|
| 2xx | success | `DONE` |
| 5xx, timeout, connection refused | transient | retry after `5s × 2^(attempt-1)`, capped at 10 min |
| 404, 409 without `refundRequired`, non-retryable gateway error | permanent (`PermanentFailure`) | `DEAD` immediately |
| 12th failed attempt | exhausted | `DEAD` (alert / manual replay) |

Delivery is **at-least-once**, so handlers must be idempotent: booking-service dedupes confirms by `paymentId` (= our `PAY...` ref, stable across retries), and refunds are guarded as described in §9.

**Fast path:** right after a capture, the same request tries to deliver the event (`deliverNow`), so in the normal case the user sees `bookingOutcome: CONFIRMED` in the `/verify` response. The relay only matters when something failed.

---

## 9. Refunds

| Trigger | Path |
|---|---|
| Booking can't take the money (seats lost after expiry, cancelled during payment, amount mismatch, second payment) | booking-service answers `409` with `refundRequired=true` → `REJECTED` → outbox `REFUND_PAYMENT` |
| Customer cancels a confirmed booking | booking-service → `POST /internal/payments/refunds` (retried by its maintenance job until accepted) → outbox `REFUND_PAYMENT` |

**Never refund twice:**
1. `UNIQUE (payment_id, event_type)`: at most one refund event per payment, however many triggers fire.
2. The handler skips payments already `REFUND_PENDING` / `REFUNDED`.
3. If the refund call reached Razorpay but our response was lost, the retry gets "already fully refunded" from Razorpay, which the adapter treats as success.

Tested: a rejected payment is refunded once; a later refund request from booking-service causes no second gateway call.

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
| `payment_ref` | Public id `PAY` + 12 chars; sent to booking-service as `paymentId` |
| `booking_ref`, `user_id` | Owner scope |
| `amount DECIMAL(14,2)`, `amount_minor BIGINT`, `currency` | Copied from booking |
| `gateway`, `gateway_order_id`, `gateway_payment_id` | Provider ids |
| `open_order_key` | Booking ref while CREATED, else NULL (§6) |
| `status`, `booking_outcome`, `failure_reason`, `refund_id` | Lifecycle |
| `captured_at`, `refunded_at`, `created_at`, `updated_at`, `version` | Audit |

Unique: `payment_ref`, `gateway_order_id`, `gateway_payment_id`, `open_order_key`. Indexes: `(booking_ref)`, `(user_id, created_at)`.

### `payment_outbox`

`payment_id`, `event_type`, `status`, `attempts`, `next_attempt_at`, `locked_by`, `locked_until`, `last_error`, timestamps. Unique `(payment_id, event_type)`; index `(status, next_attempt_at)` for the relay.

### `processed_webhook_events`

`event_id` (PK), `event_type`, `received_at`.

---

## 13. Low Level Design (LLD)

```text
com.airlinq.paymentservice
├── client/            BookingClient (+ dto/BookingView, ConfirmBookingCommand)
├── config/            FeignConfig (keeps codes + refundRequired), PaymentProperties, Security (webhook + internal open)
├── controller/        PaymentController, WebhookController (raw bytes), InternalPaymentController, DevCheckoutController (fake only)
├── entity/            Payment, OutboxEvent, ProcessedWebhookEvent
├── enums/             PaymentStatus, BookingOutcome, OutboxEventType, OutboxStatus
├── gateway/           PaymentGateway (port), RazorpayGateway, FakeGateway, HmacSigner, PaymentGatewayException
├── outbox/            OutboxRelay (claim/lease/backoff/dead-letter), OutboxScheduler,
│                      OutboxHandler (strategy) -> ConfirmBookingHandler, RefundPaymentHandler, PermanentFailure
├── repository/        PaymentRepository (conditional transitions), OutboxEventRepository (claim/complete), ...
└── service/           PaymentService/impl (orders, verify, capture, refunds), WebhookService, PaymentStateStore
```

Patterns: **port/adapter** (gateway), **strategy** (outbox handlers per event type), **transactional outbox**, **idempotent consumer** (webhooks), **competing consumers with leases** (relay).

---

## 14. API contract

### 14.1 Public (through the gateway, JWT)

| Method | Path | Body | Result |
|---|---|---|---|
| `POST` | `/api/payments/orders` | `{ "bookingRef": "AQ7K2M9P" }` | `201 {paymentRef, gatewayKeyId, gatewayOrderId, amount, amountMinor, currency, status}` |
| `POST` | `/api/payments/verify` | `{ razorpayOrderId, razorpayPaymentId, razorpaySignature }` | `200 {status: CAPTURED, bookingOutcome: CONFIRMED, ...}` |
| `GET` | `/api/payments/my?page=0&size=10` | — | Own payments |
| `GET` | `/api/payments/{paymentRef}` | — | One payment |
| `POST` | `/api/payments/dev/checkout/{gatewayOrderId}` | — | **fake gateway only**: signed checkout result |

### 14.2 Webhook (through the gateway, no JWT)

`POST /api/payments/webhook` with headers `X-Razorpay-Signature`, `X-Razorpay-Event-Id`. Configure this URL in the Razorpay dashboard (test mode), events: `payment.captured`, `payment.failed`, `refund.processed`.

### 14.3 Internal (booking-service)

`POST /internal/payments/refunds` `{ "bookingRef": "AQ7K2M9P", "paymentRef": "PAYAB12CD34EF56" }` → `202`. Idempotent.

### 14.4 Gateway route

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

Note: if booking-service is down at capture time, `/verify` still returns **200 CAPTURED** with `bookingOutcome: PENDING`. The money is safe and the outbox finishes the job.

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
```

Put the Razorpay values in the git-ignored `.env`; never in `application.yml`.

---

## 17. Testing

```bash
./mvnw -pl services/payment-service test     # with DB_PASSWORD set: MySQL-backed flow tests run too
```

**13 tests, 0 failures**, stable over repeated runs.

| Test | Proves |
|---|---|
| `HmacSignerTest` (2) | Published HMAC-SHA256 vector; checkout signature format; wrong secret / tampered message / blank secret rejected |
| `openOrderIsReusedForTheSameBooking` | One gateway order per booking; amount in paise |
| `cannotPaySomeoneElsesBookingOrOneThatIsNotAwaitingPayment` | Ownership + booking state checks |
| `forgedSignatureIsRejectedAndNothingChanges` | No capture, no outbox row, no booking call |
| `verifiedPaymentIsCapturedAndBookingConfirmed` | Happy path; booking confirmed with our payment ref + amount |
| `checkoutCallbackAndWebhookForTheSamePaymentCaptureOnlyOnce` | verify + webhook + redelivered webhook → 1 outbox row, 1 booking confirm |
| `webhookAloneCapturesWhenTheUserClosedTheTab` | Source of truth without the browser |
| `webhookWithBadSignatureIsRejected` | Forged webhook |
| `declinedAttemptThenSuccessfulRetryOnTheSameOrder` | FAILED → CAPTURED on the same order |
| `bookingServiceDownIsRetriedWithBackoffThenDelivered` | Captured despite outage; backoff scheduled; relay delivers later |
| `bookingRejectsThePaymentSoItIsRefundedExactlyOnce` | REJECTED → refund once; a later refund request causes no second refund |
| `manyRelayInstancesDeliverEachEventExactlyOnce` | 8 concurrent relays, 6 events: each delivered exactly once |

**Manual end-to-end with the fake gateway (Postman, all services running):** create booking → `POST /api/payments/orders` → `POST /api/payments/dev/checkout/{orderId}` → `POST /api/payments/verify` with that result → booking shows `CONFIRMED`, seats `BOOKED` → cancel booking → payment `REFUNDED`.

---

## 18. Interview talking points

- **"How do you know a payment really succeeded?"** HMAC signature over order|payment id, constant-time compare; webhook signature over the raw body (§5).
- **"User paid and closed the browser."** Webhook is the source of truth; same idempotent capture (§7).
- **"Payment captured but booking-service is down."** Transactional outbox, retries with backoff, dead-letter; at-least-once + idempotent consumer (§8).
- **"Two instances of the relay?"** Lease-based claim with a conditional UPDATE; why not SKIP LOCKED (§8.2).
- **"How do you prevent double refunds?"** Unique event per payment, state guard, provider idempotency (§9).
- **"Double click on Pay?"** One open order per booking via a nullable unique column (§6).
- **"Why store amounts in paise?"** Integer minor units for provider APIs; DECIMAL for display; never float.

---

## 19. Known limitations and next steps

| Limitation | Next step |
|---|---|
| Full refunds only | Partial refunds / cancellation fees from fare rules |
| `DEAD` events need manual action | Admin endpoint to list/replay dead events + alerting |
| No reconciliation report | Nightly job comparing Razorpay settlements with `payments` |
| `/internal/**` trusts the network | mTLS / service tokens |
| Processed webhook ids kept forever | TTL cleanup (Razorpay retries for about 24 h) |
| `ddl-auto: update` | Flyway migrations (platform-wide) |
