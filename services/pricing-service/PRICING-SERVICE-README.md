# AirLinq — Pricing Service (Fares, Dynamic Pricing, Baggage & Price Quotes)

> Port: **5006** · Database: **airlinq_pricing_db** · Registers with: **Eureka (8761)** · Exposed publicly only through: **API Gateway (8080)**

Pricing answers one question: **"how much does this seat cost right now, and will that number hold until payment?"** Three mechanisms carry that:

1. **Dynamic pricing** — a pluggable rule pipeline adjusts the base fare by time-to-departure (and, through an extension point, demand).
2. **Price quotes** — an immutable, expiring snapshot that booking-service charges exactly, so a fare edit during checkout never changes what the customer pays.
3. **Optimistic locking** — concurrent fare edits produce a clean `409` instead of a silent lost update.

---

## Table of Contents

1. [Scope](#1-scope)
2. [High Level Design (HLD)](#2-high-level-design-hld)
3. [Dynamic pricing engine](#3-dynamic-pricing-engine)
4. [Price quotes](#4-price-quotes)
5. [Concurrency and consistency](#5-concurrency-and-consistency)
6. [Authorization model](#6-authorization-model)
7. [Database schema](#7-database-schema)
8. [Package structure](#8-package-structure)
9. [API contract](#9-api-contract)
10. [Error codes](#10-error-codes)
11. [Inter-service calls (Feign)](#11-inter-service-calls-feign)
12. [Configuration](#12-configuration)
13. [Tests](#13-tests)

---

## 1. Scope

| Capability | Actor | Notes |
|---|---|---|
| Fare creation | Airline owner | One fare per (flight instance, cabin class, fare type) |
| Fare update / deactivation | Airline owner | Optimistic locking; soft delete (status `INACTIVE`) |
| Indicative display price | Any authenticated user | Every bookable fare response carries a per-passenger price breakdown |
| Lowest-fare lookup (bulk) | Any authenticated user | Cheapest bookable fare for up to 50 flight instances in one call |
| Baggage policy | Owner (write), any authenticated (read) | At most one per fare |
| Price quote | Any authenticated user | Binding, expiring price snapshot for N passengers |

Not owned here: seat inventory (seat-service), charging money (payment-service), bookings (booking-service). The platform is INR-only.

| Direction | Service | Purpose |
|---|---|---|
| Calls | airline-service | Caller's airline and status (`GET /api/airline/admin`); aircraft cabin capacities (`GET /api/aircraft/{id}`) |
| Calls | flight-ops-service | Flight instance owner, status, live departure (`GET /api/flight-instance/{id}`) |
| Called by | booking-service | `GET /api/pricing/quotes/{quoteId}`; rejects expired quotes, stores `totalAmount` as the booking amount |

---

## 2. High Level Design (HLD)

```text
                 Client
                   |
            API Gateway :8080   (JWT validated, X-User-* headers added)
                   |  /api/fares/**, /api/pricing/**
                   v
          Pricing Service :5006 ----Feign----> Airline Service :5002
                   |          \
                   |           ---Feign----> Flight Ops Service :5005
                   v
          MySQL airlinq_pricing_db
          (fares, baggage_policies, price_quotes, price_quote_lines)

          Booking Service :5003 ---Feign---> GET /api/pricing/quotes/{quoteId}
```

### 2.1 Create fare (owner)

```text
Owner -> POST /api/fares
  1. airline-service  GET /api/airline/admin        -> caller's airline, must be APPROVED
  2. flight-ops       GET /api/flight-instance/{id} -> must belong to that airline,
                                                       be SCHEDULED/DELAYED, depart in the future
  3. airline-service  GET /api/aircraft/{id}        -> aircraft must have seats in the cabin
  4. validate sale window (start < end, end <= departure)
  5. insert fare (unique key guards duplicates)
```

All remote calls run before the database write; no transaction is held open across the network.

### 2.2 Create quote (customer)

```text
Customer -> POST /api/pricing/quotes {fareId, passengerCount}
  1. passengerCount <= max-passengers-per-quote
  2. load fare (local)
  3. flight-ops GET /api/flight-instance/{id}    (live status + departure time)
  4. flight sellable, not departed, fare ACTIVE and inside its sale window
  5. PricingEngine.price(...)                    (pure, in memory)
  6. insert PriceQuote snapshot (lines, totals, fareVersion, expiresAt = now + quote-ttl)
```

### 2.3 Search results (read path)

`GET /api/fares/lowest?flightInstanceIds=1,2,...,20[&cabinClass=]` runs one query (`flight_instance_id IN (...) AND status = 'ACTIVE'`, served by `idx_fare_instance_status`), prices each bookable fare in memory and keeps the cheapest per instance: one HTTP call and one query per results page instead of N. Ids are de-duplicated; 1 to 50 are accepted.

---

## 3. Dynamic pricing engine

```text
base fare
   |
[FareMultiplierRule]*   each proposes a multiplier or nothing; product of all
   |
clamp to [min-multiplier, max-multiplier]   (0.80 .. 2.00)
   |
adjusted fare = round(base x multiplier)
   |
[ChargeRule]*           each adds a line computed on the adjusted fare
   |
total = sum of rounded lines
```

`PricingEngine` is stateless. Rules are Spring beans injected as lists and ordered with `@Order`. All inputs, including "now", arrive in a `PricingContext`, so rules are pure functions. A `DYNAMIC_PRICING` line is emitted only when the adjusted fare differs from the base; `capped: true` reports that the clamp applied.

| Multiplier rule | Tiers |
|---|---|
| `AdvancePurchaseRule` (days to departure) | 60+ -> 0.90 · 30–59 -> none · 14–29 -> 1.10 · 7–13 -> 1.25 · under 7 -> 1.50 |
| `LoadFactorRule` (sold / cabin seats) | under 50% -> none · 50–74% -> 1.10 · 75–89% -> 1.25 · 90%+ -> 1.50 |

The load factor comes from the `LoadFactorProvider` interface. The registered implementation, `NoOpLoadFactorProvider`, returns empty, so `LoadFactorRule` is currently neutral; the engine does not depend on where the value comes from.

**Charge rules:** `GstTaxRule` adds 5% of the adjusted fare for `ECONOMY` and 12% for `PREMIUM_ECONOMY` / `BUSINESS` / `FIRST`; `ConvenienceFeeRule` adds a flat ₹150 per passenger (omitted if configured as 0).

**Money rules.** `BigDecimal` only, scale 2, `HALF_UP` (`Money`). Each line is rounded once and the total is the sum of the rounded lines, so a receipt always adds up exactly. The multiplier is kept at scale 4.

**Worked example** — economy, base ₹5,000, departure in 90 days, 2 passengers:

| Line | Amount |
|---|---|
| Base fare | 5000.00 |
| Dynamic pricing x0.9 (ADVANCE_PURCHASE x0.90) | -500.00 |
| GST 5% | 225.00 |
| Convenience fee | 150.00 |
| **Per passenger** | **4875.00** |
| **Total (x2)** | **9750.00** |

---

## 4. Price quotes

A displayed price can go stale between "show" and "pay" (owner edits the fare, or the flight crosses a pricing tier). `POST /api/pricing/quotes` prices once and stores an immutable `PriceQuote` (all columns `updatable = false`):

| Field | Purpose |
|---|---|
| `quoteRef` (UUID) | Public id; the numeric primary key is never exposed |
| `lines`, `perPassengerTotal`, `totalAmount` | The frozen price (`totalAmount = perPassengerTotal x passengerCount`) |
| `fareVersion` | Exact fare version that was priced |
| `expiresAt` | `createdAt + pricing.quote-ttl` (15 min) |
| `userId` | Only this user or a `SYSTEM_ADMIN` can read the quote |

Expiry is derived (`expired = now >= expiresAt`) and never stored, so no cleanup job is required. booking-service reads the quote with the customer's headers forwarded, rejects it if expired, and charges `totalAmount`.

---

## 5. Concurrency and consistency

### 5.1 Lost update on fares — optimistic locking, checked twice

| Check | Where | Catches |
|---|---|---|
| Application | `FareServiceImpl.update`: request `version` != stored `version` -> `409 FARE_VERSION_CONFLICT` | Client edited a stale copy |
| Database | `@Version` on `Fare`: `UPDATE fares ... SET version = 4 WHERE id = 10 AND version = 3` | Two requests racing past the application check; the loser gets `ObjectOptimisticLockingFailureException` -> `409 CONCURRENT_MODIFICATION` |

Optimistic rather than pessimistic locking: fare edits are rare and conflicts rarer, so holding row locks would cost more than it saves.

### 5.2 Duplicate creation race

`existsBy...` followed by `insert` is a check-then-act race. The unique key `uk_fare_instance_cabin_type` is the real guard; a `DataIntegrityViolationException` from a concurrent insert is mapped to the same `409 FARE_ALREADY_EXISTS`. The pre-check only produces the friendly error in the common case.

### 5.3 Idempotent baggage upsert

`PUT /api/fares/{fareId}/baggage-policy` is create-or-replace. Two concurrent first-time PUTs are resolved by `uk_baggage_fare (fare_id)`: one inserts, the other gets `409 BAGGAGE_POLICY_ALREADY_EXISTS`, and its retry becomes an update.

### 5.4 Transaction boundaries

Feign calls always run before a transaction opens; local read-modify-write runs inside a `TransactionTemplate`. A transaction never waits on a 3-second network timeout while holding a pooled connection and row locks.

### 5.5 Denormalised flight data

`Fare` copies `flightNumber` and `departureUtc` from flight-ops so listings need no remote call.

| Path | Departure used | Effect if the flight was rescheduled |
|---|---|---|
| Display price (`FareResponse.currentPrice`) | Stored copy | Indicative price may be slightly off |
| Quote | Live flight-ops value | Always correct; this is the number that is charged |

---

## 6. Authorization model

The gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`; `HeaderAuthenticationFilter` turns them into a Spring Security principal and `@PreAuthorize` enforces roles. The airline id is never taken from the request; it is resolved from the caller through airline-service.

- **Writes** (`POST/PUT/DELETE /api/fares/**`, baggage `PUT`) require `AIRLINE_OWNER`. Fare creation also requires an `APPROVED` airline and a flight instance owned by it (else `403`); update, delete and baggage upsert load the fare by `(id, airline_id)`, so another airline's fare is a `404`.
- **Reads** (fares, lowest fares, baggage policy) are open to any authenticated user.
- **Quotes**: any authenticated user can create one; `GET` returns only the caller's own quote, or any quote for `SYSTEM_ADMIN`, otherwise `404`.

Returning `404` instead of `403` for other users' fares and quotes avoids confirming that an id exists.

---

## 7. Database schema

```text
fares 1 ─── 0..1 baggage_policies          (FK baggage_policies.fare_id)
price_quotes 1 ─── * price_quote_lines     (price_quotes.fare_id is a plain id, not an FK:
                                            a quote survives whatever happens to the fare)
```

**`fares`**

| Column | Type | Notes |
|---|---|---|
| id | BIGINT PK | |
| airline_id | BIGINT | Owner scope |
| flight_instance_id | BIGINT | From flight-ops |
| flight_number, departure_utc | VARCHAR(10), TIMESTAMP | Denormalised (§5.5) |
| cabin_class | VARCHAR(20) | ECONOMY / PREMIUM_ECONOMY / BUSINESS / FIRST |
| fare_type | VARCHAR(20) | SAVER / STANDARD / FLEX |
| base_fare | DECIMAL(12,2) | |
| currency | VARCHAR(3) | `INR` |
| refundable, changeable | BOOLEAN | Fare conditions |
| sale_start, sale_end | TIMESTAMP NULL | Optional sale window |
| status | VARCHAR(20) | ACTIVE / INACTIVE |
| version | BIGINT | Optimistic lock |
| created_at, updated_at | | |

- `UNIQUE uk_fare_instance_cabin_type (flight_instance_id, cabin_class, fare_type)`
- `INDEX idx_fare_instance_status (flight_instance_id, status)` — per-instance listing and the bulk `IN (...)` query

**`baggage_policies`** — `fare_id`, `cabin_bag_pieces`, `cabin_bag_max_kg`, `checked_bag_pieces`, `checked_bag_max_kg`, `extra_bag_fee DECIMAL(10,2)`, `notes`, `version`, timestamps; `UNIQUE uk_baggage_fare (fare_id)`.

**`price_quotes`** — `quote_ref`, `user_id`, `fare_id`, `fare_version`, `flight_instance_id`, `flight_number`, `cabin_class`, `fare_type`, `currency`, `passenger_count`, `applied_multiplier DECIMAL(6,4)`, `per_passenger_total DECIMAL(12,2)`, `total_amount DECIMAL(14,2)`, `created_at`, `expires_at`; `UNIQUE uk_quote_ref (quote_ref)`, `INDEX idx_quote_user (user_id)`.

**`price_quote_lines`** — `@ElementCollection` keyed by `quote_id` with `@OrderColumn line_no` (receipt order preserved): `line_type`, `code`, `description`, `amount DECIMAL(12,2)`.

---

## 8. Package structure

```text
com.airlinq.pricingservice
├── client/       AirlineClient, FlightClient (+ dto/)
├── config/       SecurityConfig, HeaderAuthenticationFilter, FeignConfig, FeignRequestInterceptor,
│                 PricingProperties, ClockConfig
├── controller/   FareController, BaggagePolicyController, QuoteController
├── entity/       Fare, BaggagePolicy, PriceQuote, QuoteLine (@Embeddable)
├── pricing/      PricingEngine, PricingContext, PriceBreakdown, Money, LoadFactorProvider, ...
│   └── rule/     AdvancePurchaseRule, LoadFactorRule, GstTaxRule, ConvenienceFeeRule
├── service/      FareService, BaggagePolicyService, QuoteService, AirlineOwnership, FarePricer (+ impl/)
└── dto/, enums/, exception/, repository/, util/
```

The `pricing` package has no dependency on JPA or Spring Data: rules are strategies, `PricingEngine` is the pipeline, `FarePricer` adapts a `Fare` into a `PricingContext`, and `PriceLine` / `Multiplier` / `PriceBreakdown` are immutable value objects. A `Clock` bean (`ClockConfig`) is injected wherever time matters, so tier boundaries and expiry are deterministic in tests.

---

## 9. API contract

All calls go through the gateway (`http://localhost:8080`, `Authorization: Bearer <jwt>`). Gateway route: `lb://pricing-service`, `Path=/api/fares/**,/api/pricing/**`.

### 9.1 Fares

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/fares` | Owner | Create fare, `201` |
| `GET` | `/api/fares/airline?page=0&size=20` | Owner | Own fares, paged (size 1–100), sorted by departure |
| `GET` | `/api/fares/{id}` | Any | Fare + indicative price |
| `GET` | `/api/fares/flight-instance/{flightInstanceId}?cabinClass=` | Any | Bookable fares, cheapest first |
| `GET` | `/api/fares/lowest?flightInstanceIds=1,2,3&cabinClass=` | Any | Cheapest bookable fare per instance (1–50 ids) |
| `PUT` | `/api/fares/{id}` | Owner | Update; must send the `version` that was read |
| `DELETE` | `/api/fares/{id}` | Owner | Deactivate (soft delete), `204` |

Create body: `flightInstanceId`, `cabinClass`, `fareType`, `baseFare` (>= 1.00), `refundable`, `changeable`, optional `saleStart` / `saleEnd`. Response (abridged); `currentPrice` is `null` when the fare is not bookable (inactive, outside the sale window, or departed):

```json
{
  "id": 10, "flightInstanceId": 500, "flightNumber": "AQ101", "cabinClass": "ECONOMY", "fareType": "SAVER",
  "baseFare": 5000.00, "status": "ACTIVE", "bookable": true, "version": 0,
  "currentPrice": {
    "baseFare": 5000.00, "appliedMultiplier": 0.9000, "capped": false, "adjustedFare": 4500.00,
    "taxes": 225.00, "fees": 150.00, "total": 4875.00, "lines": [ ... ],
    "appliedRules": [ { "code": "ADVANCE_PURCHASE", "factor": 0.90, "description": "Early booking (60+ days before departure)" } ]
  }
}
```

Update replaces all editable fields (`baseFare`, `refundable`, `changeable`, `saleStart`, `saleEnd`, `status`) and re-validates the sale window:

```json
PUT /api/fares/10
{ "version": 0, "baseFare": 5500.00, "refundable": false, "changeable": true, "status": "ACTIVE" }
```

### 9.2 Baggage policy

| Method | Path | Role | Description |
|---|---|---|---|
| `PUT` | `/api/fares/{fareId}/baggage-policy` | Owner | Create or replace (idempotent) |
| `GET` | `/api/fares/{fareId}/baggage-policy` | Any | Read |

```json
PUT /api/fares/10/baggage-policy
{ "cabinBagPieces": 1, "cabinBagMaxKg": 7, "checkedBagPieces": 1, "checkedBagMaxKg": 15, "extraBagFee": 1500.00 }
```

### 9.3 Quotes

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/pricing/quotes` | Any | Create binding quote, `201` |
| `GET` | `/api/pricing/quotes/{quoteId}` | Any (own) | Read quote; used by booking-service |

```json
POST /api/pricing/quotes
{ "fareId": 10, "passengerCount": 2 }

201 Created
{
  "quoteId": "3f1c6a0e-8f7b-4a51-9d3e-0c2b7a9e4d11",
  "fareId": 10, "fareVersion": 0, "flightInstanceId": 500, "flightNumber": "AQ101",
  "cabinClass": "ECONOMY", "fareType": "SAVER", "currency": "INR",
  "passengerCount": 2, "appliedMultiplier": 0.9000,
  "lines": [
    { "type": "BASE_FARE", "code": "BASE_FARE", "description": "Base fare", "amount": 5000.00 },
    { "type": "DYNAMIC_ADJUSTMENT", "code": "DYNAMIC_PRICING", "description": "Dynamic pricing x0.9 (ADVANCE_PURCHASE x0.90)", "amount": -500.00 },
    { "type": "TAX", "code": "GST", "description": "GST 5%", "amount": 225.00 },
    { "type": "FEE", "code": "CONVENIENCE_FEE", "description": "Convenience fee", "amount": 150.00 }
  ],
  "perPassengerTotal": 4875.00, "totalAmount": 9750.00,
  "createdAt": "2026-01-01T00:00:00Z", "expiresAt": "2026-01-01T00:15:00Z", "expired": false
}
```

---

## 10. Error codes

All errors use the shared `ApiError` shape (`timestamp, status, error, code, message, path, fieldErrors`).

| HTTP | Code | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | Bean validation failed (see `fieldErrors`) |
| 400 | `MALFORMED_REQUEST` | Unreadable JSON, bad enum value, missing/invalid query param |
| 400 | `CABIN_CLASS_NOT_ON_AIRCRAFT` | Aircraft has no seats in that cabin |
| 400 | `INVALID_SALE_WINDOW`, `SALE_END_AFTER_DEPARTURE` | Sale window invalid |
| 400 | `TOO_MANY_PASSENGERS` | More than `max-passengers-per-quote` |
| 400 | `FLIGHT_INSTANCE_IDS_MUST_BE_1_TO_50`, `INVALID_PAGE_REQUEST` | Bulk / paging limits |
| 403 | `ACCESS_DENIED` | Wrong role, flight instance of another airline, or downstream 401/403 |
| 404 | `FARE_NOT_FOUND`, `QUOTE_NOT_FOUND`, `BAGGAGE_POLICY_NOT_FOUND` | Missing (or not the caller's) |
| 404 | `FLIGHT_INSTANCE_NOT_FOUND`, `AIRCRAFT_NOT_FOUND`, `AIRLINE_NOT_FOUND` | Downstream returned 404 |
| 409 | `FARE_ALREADY_EXISTS`, `BAGGAGE_POLICY_ALREADY_EXISTS` | Unique key (including races) |
| 409 | `FARE_VERSION_CONFLICT` | Client sent a stale `version` |
| 409 | `CONCURRENT_MODIFICATION` | Two transactions raced on the same row |
| 409 | `CONSTRAINT_VIOLATION` | Any other database constraint violation |
| 409 | `AIRLINE_NOT_APPROVED`, `FLIGHT_INSTANCE_NOT_SELLABLE`, `FLIGHT_ALREADY_DEPARTED`, `FARE_NOT_ON_SALE` | Business state forbids the action |
| 503 | `AIRLINE_SERVICE_UNAVAILABLE`, `FLIGHT_SERVICE_UNAVAILABLE`, `DEPENDENCY_UNAVAILABLE` | Dependency failed, unreachable, or timed out |

---

## 11. Inter-service calls (Feign)

- `AirlineClient` (`airline-service`) and `FlightClient` (`flight-ops-service`) are resolved through Eureka.
- `FeignRequestInterceptor` forwards `X-User-Id`, `X-User-Email`, `X-User-Role` from the incoming request, so airline-service can resolve "my airline" for the caller.
- Timeouts: connect 3 s, read 3 s for both clients (default client config: read 5 s).
- `FeignConfig.errorDecoder` keeps downstream semantics instead of turning everything into an outage:

| Downstream result | Becomes |
|---|---|
| 404 | `404` with a specific code chosen by method (`FLIGHT_INSTANCE_NOT_FOUND`, `AIRCRAFT_NOT_FOUND`, `AIRLINE_NOT_FOUND`) |
| 401 / 403 | `403 ACCESS_DENIED` |
| Any other error status (incl. 5xx, no registered instance) | `503 AIRLINE_SERVICE_UNAVAILABLE` / `FLIGHT_SERVICE_UNAVAILABLE` |
| Connection refused / read timeout (`RetryableException`) | `503 DEPENDENCY_UNAVAILABLE` |

---

## 12. Configuration

Datasource `jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_pricing_db}` (password from `DB_PASSWORD`), `ddl-auto: update`, `open-in-view: false`. Eureka client `${EUREKA_URL:http://localhost:8761/eureka}` with `prefer-ip-address: true`; actuator exposes `health` and `info` without authentication.

```yaml
pricing:
  min-multiplier: 0.80
  max-multiplier: 2.00
  economy-tax-rate: 0.05
  premium-tax-rate: 0.12
  convenience-fee: 150.00
  quote-ttl: 15m
  max-passengers-per-quote: 9
```

---

## 13. Tests

15 unit tests, no database or network required. Run: `./mvnw -pl services/pricing-service test`

| Test class | What it proves |
|---|---|
| `PricingEngineTest` | Early-booking discount then GST and fee (₹4,875 example); last-minute full business cabin capped at 2.0x with 12% GST; neutral window adds no adjustment line; per-line rounding (999.99 x 1.10) with lines summing to the total; tier boundary at exactly 60 days |
| `FareServiceImplTest` | Stale `version` -> `409` and nothing written; current version applied; cannot price another airline's flight; cabin must exist on the aircraft; unique-key race -> `FARE_ALREADY_EXISTS` |
| `QuoteServiceImplTest` | Quote freezes per-passenger and total price with fare version and 15-minute expiry; uses live departure, not the stored copy; cancelled flight cannot be quoted; passenger limit checked before any lookup; another user's quote -> `404` |
