# AirLinq — Pricing Service (Fares, Dynamic Pricing, Baggage & Price Quotes)

> Port: **5006** · Database: **airlinq_pricing_db** · Registers with: **Eureka (8761)** · Exposed publicly only through: **API Gateway (8080)**
>
> Build this **after** Flight Ops Service. **Before** Booking Service, which charges the quotes this service issues.

Pricing answers one question: **"how much does this seat cost, right now, and can I trust that number until I pay?"**

The naive version (store a fare row with a hand-typed tax amount, return it) breaks in three ways that matter in an interview:

1. **Prices are static.** Real airlines price by time-to-departure and demand. Here a pluggable rule engine does that.
2. **The price can change between "show" and "pay".** If an owner edits a fare while a customer is on the payment page, what does the customer pay? Here the answer is a **price quote**: an immutable, expiring snapshot that booking-service charges exactly.
3. **Concurrent edits silently overwrite each other.** Two people editing the same fare is the classic *lost update*. Here **optimistic locking** turns it into a clean `409`.

---

## Table of Contents

1. [Scope — what this service owns](#1-scope--what-this-service-owns)
2. [What's new compared to the previous services](#2-whats-new-compared-to-the-previous-services)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [The dynamic pricing engine](#4-the-dynamic-pricing-engine)
5. [Price quotes — why a snapshot](#5-price-quotes--why-a-snapshot)
6. [Concurrency and consistency](#6-concurrency-and-consistency)
7. [Authorization model](#7-authorization-model)
8. [Domain model and database design](#8-domain-model-and-database-design)
9. [Low Level Design (LLD)](#9-low-level-design-lld)
10. [API contract](#10-api-contract)
11. [Error codes](#11-error-codes)
12. [Feign — consuming two services](#12-feign--consuming-two-services)
13. [Configuration](#13-configuration)
14. [Testing](#14-testing)
15. [Interview talking points](#15-interview-talking-points)
16. [Known limitations and next steps](#16-known-limitations-and-next-steps)

---

## 1. Scope — what this service owns

**In scope**

| Capability | Actor | Notes |
|---|---|---|
| Fare creation | Airline owner | One fare per (flight instance, cabin class, fare type) |
| Fare update / deactivation | Airline owner | Optimistic locking; soft delete (status `INACTIVE`) |
| Dynamic display price | Any authenticated user | Every fare response carries an indicative per-passenger price |
| Lowest-fare lookup (bulk) | Any authenticated user | "From ₹X" badges for a whole search results page in one call |
| Baggage policy | Airline owner (write), anyone (read) | Exactly one per fare |
| Price quote | Any authenticated user | Binding, expiring price snapshot for N passengers |

**Out of scope**

- Seat inventory and "how many seats are left" — Seat Service. Pricing reads it through `LoadFactorProvider` (see §4.4).
- Charging money — Payment Service.
- Creating the booking — Booking Service, which reads a quote by id.
- Multi-currency. The platform is INR-only; taxes and fees are configured in INR.

**Dependencies (this service calls)**

| Service | Why |
|---|---|
| airline-service | Who owns the caller's airline? Is it `APPROVED`? Does the aircraft have this cabin? |
| flight-ops-service | Does the flight instance exist, belong to the owner, and is it still sellable? Live departure time for quotes. |

**Consumers (call this service)**

| Consumer | Why |
|---|---|
| Client (search screen) | `GET /api/fares/lowest?flightInstanceIds=...` |
| Client (fare selection) | `GET /api/fares/flight-instance/{id}` then `POST /api/pricing/quotes` |
| Booking Service (next) | `GET /api/pricing/quotes/{quoteId}` — the amount to charge |

---

## 2. What's new compared to the previous services

| Concept | Where | Why it matters |
|---|---|---|
| **Strategy pattern + rule pipeline** | `pricing/` package | Adding a pricing signal = one new class; the engine never changes (open/closed principle) |
| **Money done properly** | `Money`, `BigDecimal`, `HALF_UP` | Each line rounded once; total = sum of rounded lines, so receipts always add up |
| **Optimistic locking** | `@Version` on `Fare` + `version` in the update request | Prevents lost updates without holding database locks |
| **Immutable snapshot entity** | `PriceQuote` | Decouples "the price I saw" from "the fare as it is now" |
| **Read path vs write path** | Display prices vs quotes | Display uses denormalised data (fast); quotes re-check live data (correct) |
| **Injected `Clock`** | `ClockConfig` | Time-dependent logic is deterministic in tests |
| **Dependency inversion for a missing service** | `LoadFactorProvider` | The engine is ready for seat-service before seat-service exists |
| **Precise downstream error mapping** | `FeignConfig` | A downstream 404 stays 404; only real outages become 503 |

---

## 3. High Level Design (HLD)

### 3.1 Position in the platform

```text
                 Client
                   |
                   v
            API Gateway :8080   (JWT validated here, X-User-* headers added)
                   |
     /api/fares/**, /api/pricing/**
                   |
                   v
          Pricing Service :5006 ----Feign----> Airline Service :5002
                   |          \
                   |           ---Feign----> Flight Ops Service :5005
                   v
          MySQL airlinq_pricing_db
          (fares, baggage_policies, price_quotes, price_quote_lines)

          Booking Service :5003 (next) ---Feign---> GET /api/pricing/quotes/{quoteId}
```

### 3.2 Create-fare flow (owner)

```text
Owner -> POST /api/fares
  1. airline-service  GET /api/airline/admin        -> caller's airline, must be APPROVED
  2. flight-ops       GET /api/flight-instance/{id} -> must belong to that airline,
                                                       be SCHEDULED/DELAYED, depart in the future
  3. airline-service  GET /api/aircraft/{id}        -> aircraft must have seats in the cabin
  4. validate sale window (start < end <= departure)
  5. LOCAL write: insert fare (unique key guards duplicates)      <- only now touch the DB
```

All remote calls happen **before** the database write. A transaction is never held open while waiting on the network.

### 3.3 Quote flow (customer)

```text
Customer -> POST /api/pricing/quotes {fareId, passengerCount}
  1. load fare                                   (local)
  2. flight-ops GET /api/flight-instance/{id}    (LIVE status + departure time)
  3. checks: flight sellable, not departed, fare ACTIVE and inside sale window
  4. PricingEngine.price(...)                    (pure, in memory)
  5. insert PriceQuote snapshot (lines, total, fareVersion, expiresAt = now + 15m)
  6. return quoteId
```

### 3.4 Search flow — the read path

```text
Client searches flights (flight-ops) -> gets 20 flight instance ids
Client -> GET /api/fares/lowest?flightInstanceIds=1,2,...,20[&cabinClass=ECONOMY]
  1 SQL query: WHERE flight_instance_id IN (...) AND status = 'ACTIVE'  (uses idx_fare_instance_status)
  price each bookable fare in memory, keep the cheapest per instance
```

One HTTP call and one query for the whole page, instead of 20 calls (N+1 over HTTP). Capped at 50 ids per call.

---

## 4. The dynamic pricing engine

### 4.1 Pipeline

```text
base fare
   |
   v
[FareMultiplierRule]*  each proposes a multiplier (or nothing)
   |  multiply them together
   v
clamp to [min-multiplier, max-multiplier]   (0.80 .. 2.00 by default)
   |
   v
adjusted fare = round(base x multiplier)
   |
   v
[ChargeRule]*  each adds a line computed on the adjusted fare (GST, fees)
   |
   v
total = sum of all rounded lines
```

The engine (`PricingEngine`) is stateless and thread-safe. Rules are Spring beans injected as a `List`, ordered with `@Order`. Every input, including "now", arrives in a `PricingContext` record, so rules are pure functions and trivial to unit-test.

### 4.2 Multiplier rules

**`AdvancePurchaseRule`** — time to departure

| Days to departure | Multiplier |
|---|---|
| 60+ | 0.90 (early-booking discount) |
| 30 – 59 | 1.00 (neutral, no receipt line) |
| 14 – 29 | 1.10 |
| 7 – 13 | 1.25 |
| under 7 | 1.50 |

**`LoadFactorRule`** — demand (seats sold / seats in cabin)

| Cabin load factor | Multiplier |
|---|---|
| under 50% | 1.00 (neutral) |
| 50% – 74% | 1.10 |
| 75% – 89% | 1.25 |
| 90%+ | 1.50 |

### 4.3 Charge rules

| Rule | Amount |
|---|---|
| `GstTaxRule` | 5% of adjusted fare for economy, 12% for premium economy / business / first |
| `ConvenienceFeeRule` | flat ₹150 per passenger |

### 4.4 `LoadFactorProvider` — designing for a service that does not exist yet

Seat inventory belongs to seat-service. The engine depends only on the `LoadFactorProvider` interface; today `NoOpLoadFactorProvider` returns "unknown" and `LoadFactorRule` stays neutral. When seat-service is built, a Feign-backed implementation replaces it with **zero changes** to the engine or the rules.

### 4.5 Guard rails and money rules

- **Clamp**: whatever the rules say, the price stays within 80%–200% of the base fare. Two aggressive rules can't combine into a 3x price. `capped: true` is reported when the clamp kicked in.
- **`BigDecimal` only**, never `double` (0.1 + 0.2 != 0.3 in binary floating point).
- **Round each line, then sum.** If you sum first and round once, the receipt lines can be off by ₹0.01 from the total.

### 4.6 Worked example

Economy, base ₹5,000, departure in 90 days, 2 passengers:

| Line | Amount |
|---|---|
| Base fare | 5000.00 |
| Dynamic pricing x0.9 (ADVANCE_PURCHASE x0.90) | -500.00 |
| GST 5% (on 4500.00) | 225.00 |
| Convenience fee | 150.00 |
| **Per passenger** | **4875.00** |
| **Total (x2)** | **9750.00** |

---

## 5. Price quotes — why a snapshot

**The problem.** A customer sees ₹4,875, spends 5 minutes entering passenger details, and pays. Meanwhile:
- the owner raised the base fare, or
- the flight crossed the "under 30 days" boundary and the dynamic price went up.

If booking-service re-priced at payment time, the customer would be charged a number they never saw.

**The design.** `POST /api/pricing/quotes` computes the price once and stores it as an immutable `PriceQuote`:

| Field | Purpose |
|---|---|
| `quoteRef` (UUID) | Public id. Unguessable; the numeric primary key is never exposed |
| `lines`, `perPassengerTotal`, `totalAmount` | The frozen price |
| `fareVersion` | Exactly which version of the fare was priced (audit / disputes) |
| `expiresAt` | Quote is honoured for 15 minutes (`pricing.quote-ttl`) |
| `userId` | Only the quoting user (or an admin) can read it |

**What booking-service will do with it** (next service):
1. `GET /api/pricing/quotes/{quoteId}` with the customer's headers forwarded.
2. Reject if `expired: true` → the client asks for a fresh quote.
3. Store `totalAmount` on the booking and charge exactly that.

Expiry is derived (`now >= expiresAt`), never stored, so no cleanup job is needed for correctness.

---

## 6. Concurrency and consistency

### 6.1 Lost update on fares — optimistic locking, checked twice

Scenario: owner A and owner-side admin B both open fare #10 (version 3). A sets ₹5,500 and saves. B sets ₹6,000 and saves. Without protection, A's change silently disappears.

| Check | Where | Catches |
|---|---|---|
| **1. Application** | `FareServiceImpl.update`: `request.version != stored.version` → `409 FARE_VERSION_CONFLICT` | The client edited a stale copy (the common case: minutes apart) |
| **2. Database** | `@Version` → Hibernate issues `UPDATE fares SET ... , version = 4 WHERE id = 10 AND version = 3` | Two requests racing in the same millisecond: both pass check 1, only one `UPDATE` matches a row; the other gets `ObjectOptimisticLockingFailureException` → `409 CONCURRENT_MODIFICATION` |

**Why optimistic, not pessimistic (`SELECT ... FOR UPDATE`)?** Fare edits are rare and conflicts rarer. Optimistic locking holds no locks and costs nothing when there is no conflict. Pessimistic locking makes sense when conflicts are frequent and retrying is expensive, like seat holds (next service).

### 6.2 Duplicate fare creation race

`existsBy...` then `insert` is a check-then-act race: two concurrent creates can both see "doesn't exist". The **unique key `uk_fare_instance_cabin_type`** is the real guarantee; the pre-check only produces a friendly error in the common case. A constraint violation from the race is mapped to the same `409 FARE_ALREADY_EXISTS`.

### 6.3 Idempotent baggage upsert

`PUT /api/fares/{fareId}/baggage-policy` is create-or-replace, so retrying the same request leaves the same state (idempotent). Two *first-time* PUTs racing are resolved by the unique key on `fare_id`: one inserts, the other gets `409`, and its retry becomes a normal update.

### 6.4 Transaction boundaries

- Remote (Feign) calls always run **before** a transaction opens. A transaction waiting on a 3-second Feign timeout would hold a pooled connection and row locks for 3 seconds.
- Local read-modify-write runs inside `TransactionTemplate` (explicit, testable, and no self-invocation proxy surprises like `@Transactional` on a private method).

### 6.5 Stale denormalised data — a deliberate trade-off

`Fare` copies `flightNumber` and `departureUtc` from flight-ops so listings need no remote call. If the flight is rescheduled, the copy is stale:

| Path | Uses | Consequence of staleness |
|---|---|---|
| Display price (`FareResponse.currentPrice`) | Stored copy | Indicative price may be slightly off. Acceptable: it is labelled indicative |
| Quote | **Live** flight-ops call | Always correct; this is the number that becomes money |

---

## 7. Authorization model

The gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`. The airline id is **never** accepted from the request body; it is derived from the caller via airline-service.

| Endpoint | Role | Service-level rule |
|---|---|---|
| `POST /api/fares` | `AIRLINE_OWNER` | Airline `APPROVED`; flight instance owned; cabin exists on aircraft |
| `GET /api/fares/airline` | `AIRLINE_OWNER` | Own fares only |
| `PUT /api/fares/{id}` | `AIRLINE_OWNER` | Own fare only (someone else's → 404); version must match |
| `DELETE /api/fares/{id}` | `AIRLINE_OWNER` | Own fare only; soft delete |
| `PUT /api/fares/{fareId}/baggage-policy` | `AIRLINE_OWNER` | Own fare only |
| `GET /api/fares/{id}`, `/flight-instance/{id}`, `/lowest`, `/{fareId}/baggage-policy` | any authenticated | Read-only product data |
| `POST /api/pricing/quotes` | any authenticated | Quote owned by caller |
| `GET /api/pricing/quotes/{quoteId}` | any authenticated | Own quote only (someone else's → 404), admin can read all |

Returning **404 instead of 403** for other people's fares and quotes avoids confirming that the id exists (prevents enumeration).

---

## 8. Domain model and database design

```text
fares 1 ─── 0..1 baggage_policies
price_quotes 1 ─── * price_quote_lines        (price_quotes.fare_id is a plain id, not an FK:
                                               a quote must survive whatever happens to the fare)
```

### `fares`

| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK | |
| airline_id | BIGINT | Owner scope |
| flight_instance_id | BIGINT | From flight-ops |
| flight_number, departure_utc | | Denormalised (§6.5) |
| cabin_class | VARCHAR(20) | ECONOMY / PREMIUM_ECONOMY / BUSINESS / FIRST |
| fare_type | VARCHAR(20) | SAVER / STANDARD / FLEX |
| base_fare | DECIMAL(12,2) | |
| currency | CHAR(3) | INR |
| refundable, changeable | BOOLEAN | Fare conditions |
| sale_start, sale_end | TIMESTAMP NULL | Optional sale window |
| status | VARCHAR(20) | ACTIVE / INACTIVE ("expired" is derived, never stored) |
| version | BIGINT | Optimistic lock |
| created_at, updated_at | | |

- `UNIQUE uk_fare_instance_cabin_type (flight_instance_id, cabin_class, fare_type)`
- `INDEX idx_fare_instance_status (flight_instance_id, status)` — serves both the per-instance listing and the bulk `IN (...)` lowest-fare query.

### `baggage_policies`

cabin/checked pieces and max kg, `extra_bag_fee DECIMAL(10,2)`, `notes`, `version`; `UNIQUE (fare_id)`.

### `price_quotes` / `price_quote_lines`

All columns `updatable = false` (the entity is a snapshot). `UNIQUE (quote_ref)`, `INDEX (user_id)`. Lines are an `@ElementCollection` with an `@OrderColumn` so the receipt order is preserved.

---

## 9. Low Level Design (LLD)

### 9.1 Package structure

```text
com.airlinq.pricingservice
├── client/                 AirlineClient, FlightClient (+ dto/)
├── config/                 Security, header auth filter, Feign (error decoder, header forwarding),
│                           PricingProperties (@ConfigurationProperties), ClockConfig
├── controller/             FareController, BaggagePolicyController, QuoteController
├── dto/request|response/
├── entity/                 Fare, BaggagePolicy, PriceQuote, QuoteLine (@Embeddable)
├── enums/
├── exception/              GlobalExceptionHandler + domain exceptions
├── pricing/                PricingEngine, PricingContext, PriceBreakdown, PriceLine, Multiplier, Money,
│   │                       LoadFactorProvider, NoOpLoadFactorProvider
│   └── rule/               FareMultiplierRule, ChargeRule,
│                           AdvancePurchaseRule, LoadFactorRule, GstTaxRule, ConvenienceFeeRule
├── repository/
├── service/                FareService, BaggagePolicyService, QuoteService,
│   │                       AirlineOwnership (ownership checks), FarePricer (Fare -> engine adapter)
│   └── impl/
└── util/                   CurrentUser
```

The `pricing` package has **no dependency on JPA entities or Spring Data**. `FarePricer` adapts a `Fare` into a `PricingContext`. The engine could be extracted into a library unchanged.

### 9.2 Design patterns used

| Pattern | Where | Why |
|---|---|---|
| Strategy | `FareMultiplierRule`, `ChargeRule` implementations | Interchangeable pricing signals |
| Pipeline / chain | `PricingEngine.price` | Fixed order: multipliers → clamp → charges → total |
| Adapter | `FarePricer` | Keeps the engine independent of the persistence model |
| Dependency inversion | `LoadFactorProvider` | High-level pricing doesn't depend on seat-service details |
| Snapshot / Memento | `PriceQuote` | Freezes state at a point in time |
| Value object | `PriceLine`, `Multiplier`, `PriceBreakdown` records | Immutable, thread-safe |

---

## 10. API contract

All calls go through the gateway: `http://localhost:8080` with `Authorization: Bearer <jwt>`.

### 10.1 Fares

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/fares` | Owner | Create fare |
| `GET` | `/api/fares/airline?page=0&size=20` | Owner | Own fares, paged (max 100) |
| `GET` | `/api/fares/{id}` | Any | Fare + indicative price |
| `GET` | `/api/fares/flight-instance/{flightInstanceId}?cabinClass=` | Any | Bookable fares, cheapest first |
| `GET` | `/api/fares/lowest?flightInstanceIds=1,2,3&cabinClass=` | Any | Cheapest bookable fare per instance (max 50 ids) |
| `PUT` | `/api/fares/{id}` | Owner | Update (must send `version`) |
| `DELETE` | `/api/fares/{id}` | Owner | Deactivate (soft delete), `204` |

**Create**

```json
POST /api/fares
{
  "flightInstanceId": 500,
  "cabinClass": "ECONOMY",
  "fareType": "SAVER",
  "baseFare": 5000.00,
  "refundable": false,
  "changeable": true,
  "saleStart": null,
  "saleEnd": "2026-03-01T00:00:00Z"
}
```

**Response (abridged)**

```json
{
  "id": 10,
  "flightInstanceId": 500,
  "flightNumber": "AQ101",
  "cabinClass": "ECONOMY",
  "fareType": "SAVER",
  "baseFare": 5000.00,
  "status": "ACTIVE",
  "bookable": true,
  "version": 0,
  "currentPrice": {
    "baseFare": 5000.00,
    "appliedMultiplier": 0.9000,
    "capped": false,
    "adjustedFare": 4500.00,
    "taxes": 225.00,
    "fees": 150.00,
    "total": 4875.00,
    "lines": [ ... ],
    "appliedRules": [ { "code": "ADVANCE_PURCHASE", "factor": 0.90, "description": "Early booking (60+ days before departure)" } ]
  }
}
```

**Update** — full replacement of editable fields, with the version you read:

```json
PUT /api/fares/10
{ "version": 0, "baseFare": 5500.00, "refundable": false, "changeable": true, "status": "ACTIVE" }
```

### 10.2 Baggage policy

| Method | Path | Role | Description |
|---|---|---|---|
| `PUT` | `/api/fares/{fareId}/baggage-policy` | Owner | Create or replace (idempotent) |
| `GET` | `/api/fares/{fareId}/baggage-policy` | Any | Read |

```json
PUT /api/fares/10/baggage-policy
{ "cabinBagPieces": 1, "cabinBagMaxKg": 7, "checkedBagPieces": 1, "checkedBagMaxKg": 15, "extraBagFee": 1500.00 }
```

### 10.3 Quotes

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/pricing/quotes` | Any | Create binding quote, `201` |
| `GET` | `/api/pricing/quotes/{quoteId}` | Any (own) | Read quote; booking-service uses this |

```json
POST /api/pricing/quotes
{ "fareId": 10, "passengerCount": 2 }
```

```json
{
  "quoteId": "3f1c6a0e-8f7b-4a51-9d3e-0c2b7a9e4d11",
  "fareId": 10,
  "fareVersion": 0,
  "flightInstanceId": 500,
  "flightNumber": "AQ101",
  "cabinClass": "ECONOMY",
  "fareType": "SAVER",
  "currency": "INR",
  "passengerCount": 2,
  "appliedMultiplier": 0.9000,
  "lines": [
    { "type": "BASE_FARE", "code": "BASE_FARE", "description": "Base fare", "amount": 5000.00 },
    { "type": "DYNAMIC_ADJUSTMENT", "code": "DYNAMIC_PRICING", "description": "Dynamic pricing x0.9 (ADVANCE_PURCHASE x0.90)", "amount": -500.00 },
    { "type": "TAX", "code": "GST", "description": "GST 5%", "amount": 225.00 },
    { "type": "FEE", "code": "CONVENIENCE_FEE", "description": "Convenience fee", "amount": 150.00 }
  ],
  "perPassengerTotal": 4875.00,
  "totalAmount": 9750.00,
  "createdAt": "2026-01-01T00:00:00Z",
  "expiresAt": "2026-01-01T00:15:00Z",
  "expired": false
}
```

### 10.4 Gateway route

```yaml
- id: pricing-service
  uri: lb://pricing-service
  predicates:
    - Path=/api/fares/**,/api/pricing/**
```

---

## 11. Error codes

All errors use the shared `ApiError` shape (`timestamp, status, error, code, message, path, fieldErrors`).

| HTTP | Code | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | Bean validation failed (see `fieldErrors`) |
| 400 | `MALFORMED_REQUEST` | Unreadable JSON, bad enum value, missing/invalid query param |
| 400 | `CABIN_CLASS_NOT_ON_AIRCRAFT` | Aircraft has no seats in that cabin |
| 400 | `INVALID_SALE_WINDOW`, `SALE_END_AFTER_DEPARTURE` | Sale window invalid |
| 400 | `TOO_MANY_PASSENGERS` | More than `max-passengers-per-quote` |
| 400 | `FLIGHT_INSTANCE_IDS_MUST_BE_1_TO_50`, `INVALID_PAGE_REQUEST` | Bulk / paging limits |
| 403 | `ACCESS_DENIED` | Wrong role, or flight instance belongs to another airline |
| 404 | `FARE_NOT_FOUND`, `QUOTE_NOT_FOUND`, `BAGGAGE_POLICY_NOT_FOUND` | Missing (or not yours) |
| 404 | `FLIGHT_INSTANCE_NOT_FOUND`, `AIRCRAFT_NOT_FOUND`, `AIRLINE_NOT_FOUND` | Downstream said 404 |
| 409 | `FARE_ALREADY_EXISTS`, `BAGGAGE_POLICY_ALREADY_EXISTS` | Unique key (including races) |
| 409 | `FARE_VERSION_CONFLICT` | Client sent a stale `version` |
| 409 | `CONCURRENT_MODIFICATION` | Two transactions raced on the same row |
| 409 | `AIRLINE_NOT_APPROVED`, `FLIGHT_INSTANCE_NOT_SELLABLE`, `FLIGHT_ALREADY_DEPARTED`, `FARE_NOT_ON_SALE` | Business state forbids the action |
| 503 | `AIRLINE_SERVICE_UNAVAILABLE`, `FLIGHT_SERVICE_UNAVAILABLE`, `DEPENDENCY_UNAVAILABLE` | Dependency down or timed out |

---

## 12. Feign — consuming two services

- `FeignRequestInterceptor` forwards `X-User-*` headers so airline-service knows who "my airline" is.
- Timeouts: connect 3s, read 3s per dependency (`spring.cloud.openfeign.client.config`). A dead dependency fails fast with 503 instead of hanging the caller.
- `FeignConfig.errorDecoder` maps downstream status codes precisely:

| Downstream | Becomes |
|---|---|
| 404 | 404 with a specific code (`FLIGHT_INSTANCE_NOT_FOUND`, ...) |
| 401 / 403 | 403 |
| 5xx / no instance in Eureka | 503 `<SERVICE>_UNAVAILABLE` |
| connection refused / read timeout (`RetryableException`) | 503 `DEPENDENCY_UNAVAILABLE` |

(flight-service's decoder maps every downstream error to 503, which turns "not found" into "service down". Worth back-porting.)

No retries yet: `POST`-triggered calls here are reads, so retrying would be safe, but Resilience4j retry + circuit breaker are planned platform-wide (see roadmap).

---

## 13. Configuration

```yaml
server.port: 5006
spring.application.name: pricing-service
spring.datasource.url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_pricing_db}?createDatabaseIfNotExist=true...
spring.datasource.password: ${DB_PASSWORD}     # set in your environment, never committed

pricing:
  min-multiplier: 0.80
  max-multiplier: 2.00
  economy-tax-rate: 0.05
  premium-tax-rate: 0.12
  convenience-fee: 150.00
  quote-ttl: 15m
  max-passengers-per-quote: 9
```

Run locally (Eureka, gateway, user, airline, flight-ops should be up):

```bash
# from the repo root, with DB_PASSWORD set in the environment
./mvnw -pl services/pricing-service spring-boot:run
```

---

## 14. Testing

```bash
./mvnw -pl services/pricing-service test
```

15 unit tests, no database or network needed:

| Test class | What it proves |
|---|---|
| `PricingEngineTest` | Discount/surcharge tiers, GST by cabin, clamp to 2.0x, rounding (999.99 x 1.10), lines always sum to total, tier boundary at exactly 60 days |
| `FareServiceImplTest` | Stale `version` → 409 and nothing written; correct version applied; cannot price another airline's flight; cabin must exist on aircraft; unique-key race → `FARE_ALREADY_EXISTS` |
| `QuoteServiceImplTest` | Quote freezes per-passenger and total price with fare version and 15-min expiry; uses **live** departure, not the stored copy; cancelled flight can't be quoted; passenger limit; another user's quote → 404 |

**Not covered yet (planned with Testcontainers):** the real `@Version` `UPDATE ... WHERE version = ?` against MySQL with two threads, and JPA mapping of the quote lines.

**Manual end-to-end check (Postman, through `:8080`):**
1. Owner: create fare on a `SCHEDULED` instance → 201, `version: 0`.
2. Same create again → 409 `FARE_ALREADY_EXISTS`.
3. `PUT` with `version: 0` → 200, `version: 1`. Repeat with `version: 0` → 409 `FARE_VERSION_CONFLICT`.
4. Customer: `GET /api/fares/lowest?flightInstanceIds=<id>` → cheapest fare.
5. Customer: `POST /api/pricing/quotes` → quote; owner raises the fare; `GET` the quote → price unchanged.
6. Another customer: `GET` that quote → 404.
7. Stop flight-ops → `POST /api/pricing/quotes` → 503 `FLIGHT_SERVICE_UNAVAILABLE` within ~3s.

---

## 15. Interview talking points

- **"How do you prevent two admins overwriting each other's price change?"** Optimistic locking with a version in the request plus `@Version` in the DB (§6.1). Explain why not pessimistic.
- **"The price changed while the user was paying. What do they pay?"** The quote snapshot with TTL (§5), and why the quote re-reads live flight data while listings don't (§6.5).
- **"How would you add surge pricing for holidays?"** One new `FareMultiplierRule` bean. Nothing else changes (§4, open/closed).
- **"Why BigDecimal? How do you round?"** §4.5: round per line, total = sum of lines.
- **"Search results page needs 50 prices. How many calls?"** One HTTP call, one indexed query (§3.4).
- **"Check-then-insert is racy. How do you handle it?"** Unique constraint is the guarantee, the check is UX (§6.2).
- **"Why not keep a DB transaction open across the Feign calls?"** §6.4: connection pool exhaustion and lock hold time.

---

## 16. Known limitations and next steps

| Limitation | Next step |
|---|---|
| Load factor is always "unknown" | Implement a seat-service backed `LoadFactorProvider` after Seat Service |
| No caching of lowest fares | Redis cache keyed by flight instance, evicted on fare update (optional) |
| `ddl-auto: update` | Flyway migrations (platform-wide roadmap item) |
| Single currency (INR) | Store currency per fare and configure fees per currency |
| No fare-bucket inventory (e.g. "only 10 SAVER seats") | Add per-fare seat allocation checked at hold time in seat/booking |
| Unit tests only | Testcontainers MySQL test for the optimistic-lock race |
