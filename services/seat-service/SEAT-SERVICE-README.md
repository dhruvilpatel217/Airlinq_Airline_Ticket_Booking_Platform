# AirLinq — Seat Service (Seat Maps, Seat Inventory & Concurrent Seat Holds)

> Port: **5007** · Database: **airlinq_seat_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Internal API: **booking-service only**
>
> Build this **after** Flight Ops (and Airline) Service. **Before** Booking Service, which drives the hold → confirm / release saga steps implemented here.

This is the service where the platform's hardest problem lives: **two people must never get the same seat**, even when they click "Select 14C" in the same millisecond, even when a request is retried after a timeout, and even when a payment arrives after the hold expired.

The reference implementation does `findById → if AVAILABLE → set HELD → save`. Two concurrent requests both read `AVAILABLE` before either writes, and both "win": a double booking. This service replaces that with **atomic conditional updates, all-or-nothing transactions, a global lock order, and lazy expiry**, and **proves it against real MySQL with 100 concurrent threads**.

---

## Table of Contents

1. [Scope — what this service owns](#1-scope--what-this-service-owns)
2. [What's new compared to the previous services](#2-whats-new-compared-to-the-previous-services)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [Seat map → seat → seat instance model](#4-seat-map--seat--seat-instance-model)
5. [Seat status lifecycle](#5-seat-status-lifecycle)
6. [Concurrency design (read this first)](#6-concurrency-design-read-this-first)
7. [Public vs internal API — the trust boundary](#7-public-vs-internal-api--the-trust-boundary)
8. [Authorization model](#8-authorization-model)
9. [Database design](#9-database-design)
10. [Low Level Design (LLD)](#10-low-level-design-lld)
11. [API contract](#11-api-contract)
12. [Error codes](#12-error-codes)
13. [Configuration](#13-configuration)
14. [Testing — including the 100-thread race](#14-testing--including-the-100-thread-race)
15. [Interview talking points](#15-interview-talking-points)
16. [Known limitations and next steps](#16-known-limitations-and-next-steps)

---

## 1. Scope — what this service owns

**In scope**

| Capability | Actor | Notes |
|---|---|---|
| Seat map creation | Airline owner | From a compact layout spec; seat counts must match airline-service capacities |
| Seat instance generation | Airline owner | One seat instance per seat per flight instance; idempotent |
| Seat selection view | Any authenticated user | Effective status of every seat of a flight |
| Availability / load factor | Any authenticated user (and pricing later) | Per cabin: total, available, held, booked, blocked |
| Block / unblock a seat | Airline owner | Broken seat, crew rest, weight & balance |
| Hold / confirm / release / cancel | **booking-service only** | The inventory half of the booking saga |
| Expired-hold cleanup | System (scheduler) | Housekeeping only, not needed for correctness |

**Out of scope**

- The booking itself, passengers, payment — Booking / Payment Service.
- Prices and fare buckets — Pricing Service.
- Seat-selection fees (extra-legroom surcharge) — a future pricing rule.

**Dependencies**

| Service | Why |
|---|---|
| airline-service | Caller's airline (`/api/airline/admin`); aircraft ownership and cabin capacities |
| flight-ops-service | Flight instance: owner, aircraft, status, departure |

**Consumers**

| Consumer | Calls |
|---|---|
| Client (seat selection) | `GET /api/seat-instances/flight-instance/{id}` |
| Booking Service (next) | `POST /internal/seat-instances/hold \| confirm \| release \| cancel` |
| Pricing Service (later) | `GET /api/seat-instances/flight-instance/{id}/availability` → load factor |

---

## 2. What's new compared to the previous services

| Concept | Where | Why it matters |
|---|---|---|
| **Conditional UPDATE as the concurrency primitive** | `SeatInstanceRepository` | Check and write are one atomic statement; no race window |
| **All-or-nothing multi-row transaction** | `SeatHoldServiceImpl.hold` | A party of 3 gets 3 seats or none |
| **Global lock ordering** | ids sorted before claiming | Makes deadlocks impossible between overlapping holds |
| **Lazy expiry** | `tryHold` WHERE clause | Expired holds are free instantly; the sweeper is optional |
| **Idempotent saga steps** | hold / confirm / release / cancel by `holdRef` | Booking-service can retry blindly after timeouts |
| **Internal API not routed by gateway** | `/internal/**` | End users can't hold seats directly |
| **Generator from a layout spec** | `SeatLayoutGenerator` | 180 seats from one request; seat type derived, not typed |
| **Cross-service invariant** | seat counts vs aircraft capacities | Seat inventory can't disagree with the aircraft definition |
| **Real-database concurrency tests** | `SeatHoldConcurrencyTest` | Proves the guarantees on InnoDB, not on mocks |

---

## 3. High Level Design (HLD)

### 3.1 Position in the platform

```text
Client ──> API Gateway :8080 ──/api/seat-maps/**, /api/seat-instances/**──> Seat Service :5007
                                                                              │   │
                     (no route for /internal/**)                              │   ├─Feign─> Airline Service :5002
                                                                              │   └─Feign─> Flight Ops :5005
Booking Service :5003 ──Eureka/Feign── /internal/seat-instances/* ───────────>│
                                                                              v
                                                               MySQL airlinq_seat_db
                                                        (seat_maps, seats, seat_instances)
```

### 3.2 Setup flow (owner, once per aircraft / per flight)

```text
1. POST /api/seat-maps            layout spec ──> generator ──> N seats   (checked against aircraft capacities)
2. POST /api/seat-instances/generate {flightInstanceId}
                                   copies every seat of the aircraft's map ──> N seat_instances (AVAILABLE)
```

### 3.3 Booking flow (driven by booking-service — next service)

```text
Customer picks seats ─> booking-service
   1. POST /internal/seat-instances/hold     {flightInstanceId, seatInstanceIds, holdRef=bookingRef, userId}
         all seats HELD for 10 min, or 409 SEATS_UNAVAILABLE and nothing held
   2. customer pays (payment-service)
   3a. paid     ─> POST /internal/seat-instances/confirm {holdRef, seatInstanceIds}   HELD ─> BOOKED
   3b. abandoned/failed/expired ─> POST /internal/seat-instances/release {holdRef}  HELD ─> AVAILABLE
   4. later cancellation ─> POST /internal/seat-instances/cancel {holdRef}            BOOKED ─> AVAILABLE
```

---

## 4. Seat map → seat → seat instance model

| Entity | Granularity | Example | Lifetime |
|---|---|---|---|
| `SeatMap` | one per aircraft | "A320 – VT-AQA, 180 seats" | Immutable once used |
| `Seat` | one per physical seat | 14C, ECONOMY, AISLE | Owned by the map |
| `SeatInstance` | one per seat **per flight instance** | 14C on AQ101 2026-03-01, HELD | The unit of inventory |

This mirrors flight-ops: *Flight → Schedule → Instance*. The template (seat) is defined once; the sellable unit (seat instance) is generated per dated flight.

**Layout spec instead of 180 POSTs.** An owner describes cabins compactly:

```json
{ "cabinClass": "ECONOMY", "firstRow": 10, "lastRow": 39, "layout": "ABC-DEF", "extraLegroomRows": [10, 25] }
```

`'-'` is an aisle. Seat type is derived from position: outermost letter = `WINDOW`, letter next to an aisle = `AISLE`, otherwise `MIDDLE`. `"AB-DEFG-HK"` gives a 2-4-2 wide-body. Letter `I` is not allowed (airlines skip it; it looks like 1).

**Cross-service invariant.** The generated seats per cabin must equal the cabin capacities registered for that aircraft in airline-service; otherwise `400 SEAT_COUNT_MISMATCH` with a per-cabin diff. Seat inventory and aircraft definition can never disagree.

**Why seat instances copy seat details** (number, row, cabin, type): the seat-selection screen and the hold path read a single table with a single index, no joins.

---

## 5. Seat status lifecycle

```text
            hold (booking)            confirm (payment ok)
AVAILABLE ─────────────────> HELD ─────────────────────> BOOKED
    ^                          │                            │
    │   release / expiry       │                            │
    └──────────────────────────┘                            │
    ^                      cancel (booking cancelled)       │
    └───────────────────────────────────────────────────────┘

AVAILABLE <──── block / unblock (owner) ────> BLOCKED
```

- Every arrow is **one conditional UPDATE** whose `WHERE` states the allowed "from" state. An illegal or concurrent transition matches 0 rows; nothing is ever half-applied.
- **Effective status**: a `HELD` row whose `held_until` has passed is shown and treated as `AVAILABLE`.

---

## 6. Concurrency design (read this first)

### 6.1 The bug being prevented

```text
T1: SELECT ... id=14C        -> AVAILABLE
T2: SELECT ... id=14C        -> AVAILABLE
T1: UPDATE ... SET HELD (T1) -> ok
T2: UPDATE ... SET HELD (T2) -> ok      <- both customers "own" 14C
```

### 6.2 Four options compared

| Option | How | Verdict here |
|---|---|---|
| **Conditional UPDATE** (chosen) | `UPDATE ... SET HELD WHERE id=? AND status='AVAILABLE'`; rows affected = 1 means you won | Atomic in the DB, one round trip, no extra infrastructure, losers fail fast |
| Optimistic lock (`@Version`) | read, then `UPDATE ... WHERE version=?`, retry on conflict | Correct, but needs a read first and a retry loop; under a "hot seat" most attempts are wasted |
| Pessimistic lock (`SELECT ... FOR UPDATE`) | lock the row, check, update | Correct, but holds locks across application code; needs lock ordering anyway |
| Distributed lock (Redis `SET NX`) | lock key per seat | Extra infrastructure and failure modes (lock expiry vs GC pause); the DB is already the source of truth |

### 6.3 How the chosen design works

```sql
UPDATE seat_instances
   SET status='HELD', hold_ref=:ref, held_by_user_id=:user, held_until=:until, version=version+1
 WHERE id = :id AND flight_instance_id = :flight
   AND (   status = 'AVAILABLE'
        OR (status = 'HELD' AND held_until <= :now)                       -- lazy expiry
        OR (status = 'HELD' AND hold_ref = :ref AND held_by_user_id = :user))  -- idempotent retry
```

InnoDB takes an exclusive row lock for the UPDATE and evaluates the `WHERE` against the **latest committed** row. If T2 targets the seat T1 is updating, T2 waits for T1 to commit, then re-reads the row, sees `HELD`, and matches **0 rows**. Check and write are one statement, so there is no gap to race in.

### 6.4 All-or-nothing for groups

A family of 3 must get 3 seats or none. All claims run in **one transaction**; the first claim that matches 0 rows throws, and the **rollback** undoes the claims already made. The caller gets `409 SEATS_UNAVAILABLE` listing the seats that are taken, so the UI can re-render.

### 6.5 Why there are no deadlocks

T1 wants {A, B} and T2 wants {B, A}. If T1 locks A then waits for B while T2 has locked B and waits for A, that's a deadlock. Here **every hold claims seats in ascending id order**, so overlapping holds always lock their shared seats in the same order and a wait-for cycle can't form. (A `PessimisticLockingFailureException` is still mapped to a clean `409` as a safety net.) The concurrency test reads `SHOW ENGINE INNODB STATUS` before and after a 60-thread race of overlapping holds in conflicting orders and asserts **no new deadlock** was recorded.

### 6.6 Lazy expiry — correctness without a background job

Holds expire after 10 minutes. Rather than relying on a job to flip `HELD → AVAILABLE` on time, the hold query itself treats an expired hold as free. If the sweeper is down or slow, nobody is blocked. The `ExpiredHoldSweeper` only tidies rows, after an extra **grace period (5 min)**.

### 6.7 Late payment — the grace period matters

Payment can succeed seconds after the hold expired. `confirm` checks `hold_ref = :ref AND status = 'HELD'` and **ignores expiry**: if nobody else took the seat (`hold_ref` is still ours), the late payment still gets its seat. If someone else took it, `hold_ref` differs, the confirm fails with `409 HOLD_LOST`, and booking-service must re-hold or refund. The sweeper's grace period keeps `hold_ref` intact long enough for this to work.

### 6.8 Idempotency — safe retries for the saga

| Operation | Retry with same `holdRef` |
|---|---|
| hold | Succeeds again and extends `held_until` |
| confirm | Succeeds; seats already `BOOKED` by this ref count as confirmed (update first, count after) |
| release / cancel | Succeeds with `affectedSeats: 0` |

This matters because booking-service will call these over the network: if a call times out, it can't know whether the call landed, so it simply retries.

### 6.9 Sweeper on many instances

The sweeper is one idempotent `UPDATE ... WHERE status='HELD' AND held_until < cutoff`. Running it on 3 instances at once is harmless, so no distributed scheduler lock (ShedLock) is needed.

### 6.10 Generation race

Two "generate" calls for the same flight both see 0 rows and both insert. The unique key `(flight_instance_id, seat_id)` rejects the second batch; the service reports `alreadyGenerated: true`.

---

## 7. Public vs internal API — the trust boundary

| Path | Routed by gateway? | Who | Auth |
|---|---|---|---|
| `/api/seat-maps/**`, `/api/seat-instances/**` | Yes | Clients | Gateway JWT → `X-User-*` headers |
| `/internal/seat-instances/**` | **No** | booking-service via Eureka | Network boundary; user id in body |

Why: if customers could call `hold` directly, a script could hold every seat on a flight (inventory denial of service) without ever creating a booking. Only booking-service, which owns the booking rules, may hold seats.

The internal API takes `userId` in the body instead of relying on headers, because booking-service also calls `release` from scheduled jobs (expiring abandoned bookings) where there is no end-user request.

**Production hardening (not implemented):** mTLS or signed service tokens on `/internal/**`, plus a network policy so only booking-service can reach port 5007.

---

## 8. Authorization model

| Endpoint | Role | Service-level rule |
|---|---|---|
| `POST /api/seat-maps` | `AIRLINE_OWNER` | Aircraft must belong to the caller's airline; counts must match capacities |
| `DELETE /api/seat-maps/{id}` | `AIRLINE_OWNER` | Own map only; refused once seat instances exist (`SEAT_MAP_IN_USE`) |
| `GET /api/seat-maps/{id}`, `/aircraft/{id}` | any authenticated | Read-only |
| `POST /api/seat-instances/generate` | `AIRLINE_OWNER` | Airline `APPROVED`; flight instance owned, sellable, in the future |
| `GET /api/seat-instances/...` | any authenticated | Hold reference and holder are never exposed |
| `POST /api/seat-instances/{id}/block \| unblock` | `AIRLINE_OWNER` | Own airline's seats only (404 otherwise) |
| `/internal/**` | booking-service | See §7 |

---

## 9. Database design

### `seat_maps`
`id`, `airline_id`, `aircraft_id`, `name`, `total_seats`, `created_at` — `UNIQUE (aircraft_id)`, `INDEX (airline_id)`.

### `seats`
`id`, `seat_map_id` (FK), `seat_number`, `seat_row`, `column_letter`, `cabin_class`, `seat_type`, `extra_legroom` — `UNIQUE (seat_map_id, seat_number)`.

### `seat_instances`

| Column | Notes |
|---|---|
| `id` | PK; also the global lock order |
| `flight_instance_id`, `airline_id`, `seat_map_id`, `seat_id` | Scope and provenance |
| `seat_number`, `seat_row`, `cabin_class`, `seat_type`, `extra_legroom` | Copied from `seats` (no joins on the hot path) |
| `status` | AVAILABLE / HELD / BOOKED / BLOCKED |
| `hold_ref`, `held_by_user_id`, `held_until` | Who holds it and until when |
| `version` | Incremented by every transition |
| `created_at`, `updated_at` | |

| Index | Serves |
|---|---|
| `UNIQUE uk_seat_instance_flight_seat (flight_instance_id, seat_id)` | Idempotent generation |
| `idx_seat_instance_flight_status (flight_instance_id, status)` | Seat map view, availability |
| `idx_seat_instance_status_held_until (status, held_until)` | Sweeper range scan |
| `idx_seat_instance_hold_ref (hold_ref)` | release / cancel / confirm by booking |

> Column is `seat_row`, not `row_number`: `ROW_NUMBER` is a reserved word in MySQL 8 (window function). The real-MySQL test caught this; a mocked test could not have.

---

## 10. Low Level Design (LLD)

```text
com.airlinq.seatservice
├── client/            AirlineClient, FlightClient (+ dto/)
├── config/            SecurityConfig (/internal permitted), HeaderAuthenticationFilter, FeignConfig,
│                      FeignRequestInterceptor, SeatProperties, ClockConfig
├── controller/        SeatMapController, SeatInstanceController, InternalSeatController
├── dto/request|response/
├── entity/            SeatMap, Seat, SeatInstance
├── enums/             CabinClass, SeatType, SeatStatus
├── exception/         GlobalExceptionHandler, SeatsUnavailableException, HoldLostException,
│                      SeatCountMismatchException, ...
├── layout/            SeatLayoutGenerator, CabinSection, GeneratedSeat   (pure, no Spring state)
├── repository/        SeatInstanceRepository (all conditional UPDATEs), SeatMapRepository
├── scheduler/         ExpiredHoldSweeper (SchedulingConfigurer, interval from config)
├── service/           SeatMapService, SeatInstanceService, SeatHoldService, AirlineOwnership, SeatMappers
│   └── impl/
└── util/              CurrentUser
```

Separation worth pointing out:
- `SeatHoldService` (concurrency-critical, internal) is separate from `SeatInstanceService` (setup and reads, public).
- `SeatLayoutGenerator` is a pure function: trivially unit-tested, no database.
- All state transitions live in **one** repository interface, so reviewing the concurrency rules means reading one file.
- Remote calls always happen before a transaction opens (same rule as pricing).

---

## 11. API contract

Public calls go through `http://localhost:8080` with `Authorization: Bearer <jwt>`. Internal calls go directly to the service (`http://localhost:5007` locally).

### 11.1 Seat maps

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/seat-maps` | Owner | Create from layout spec, `201` |
| `GET` | `/api/seat-maps/{id}` | Any | Map with all seats |
| `GET` | `/api/seat-maps/aircraft/{aircraftId}` | Any | Map for an aircraft |
| `DELETE` | `/api/seat-maps/{id}` | Owner | Only while unused, `204` |

```json
POST /api/seat-maps
{
  "aircraftId": 3,
  "name": "A320 two-class",
  "sections": [
    { "cabinClass": "BUSINESS", "firstRow": 1,  "lastRow": 3,  "layout": "AB-CD" },
    { "cabinClass": "ECONOMY",  "firstRow": 10, "lastRow": 35, "layout": "ABC-DEF", "extraLegroomRows": [10] }
  ]
}
```
(Aircraft must be registered with BUSINESS = 12 and ECONOMY = 156 seats, otherwise `400 SEAT_COUNT_MISMATCH`.)

### 11.2 Seat instances (public)

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/seat-instances/generate` | Owner | `{ "flightInstanceId": 500 }` → `{ created, alreadyGenerated, ... }` |
| `GET` | `/api/seat-instances/flight-instance/{id}?cabinClass=` | Any | Seat-selection view |
| `GET` | `/api/seat-instances/flight-instance/{id}/availability` | Any | Counts and load factor per cabin |
| `GET` | `/api/seat-instances/{id}` | Any | One seat |
| `POST` | `/api/seat-instances/{id}/block` | Owner | AVAILABLE → BLOCKED |
| `POST` | `/api/seat-instances/{id}/unblock` | Owner | BLOCKED → AVAILABLE |

```json
GET /api/seat-instances/flight-instance/500/availability
{
  "flightInstanceId": 500,
  "cabins": [
    { "cabinClass": "ECONOMY", "total": 156, "available": 120, "held": 6, "booked": 28, "blocked": 2, "loadFactor": 0.2208 }
  ]
}
```

### 11.3 Internal (booking-service only)

| Method | Path | Body | Result |
|---|---|---|---|
| `POST` | `/internal/seat-instances/hold` | `{flightInstanceId, seatInstanceIds[1..9], holdRef, userId}` | `200 {holdRef, seats, heldUntil}` or `409 SEATS_UNAVAILABLE` |
| `POST` | `/internal/seat-instances/confirm` | `{holdRef, seatInstanceIds}` | `200 {affectedSeats}` or `409 HOLD_LOST` |
| `POST` | `/internal/seat-instances/release` | `{holdRef}` | `200 {affectedSeats}` (HELD → AVAILABLE) |
| `POST` | `/internal/seat-instances/cancel` | `{holdRef}` | `200 {affectedSeats}` (BOOKED → AVAILABLE) |

```json
409 Conflict
{
  "status": 409,
  "code": "SEATS_UNAVAILABLE",
  "message": "One or more seats are no longer available. No seat was held.",
  "fieldErrors": { "1043": "14C:HELD" }
}
```

### 11.4 Gateway route

```yaml
- id: seat-service
  uri: lb://seat-service
  predicates:
    - Path=/api/seat-maps/**,/api/seat-instances/**
# /internal/** intentionally not routed
```

---

## 12. Error codes

| HTTP | Code | When |
|---|---|---|
| 400 | `VALIDATION_FAILED`, `MALFORMED_REQUEST` | Bad body or parameters |
| 400 | `INVALID_LAYOUT`, `DUPLICATE_SEAT_LETTER`, `INVALID_ROW_RANGE`, `OVERLAPPING_ROWS`, `EXTRA_LEGROOM_ROW_OUTSIDE_SECTION` | Bad seat map spec |
| 400 | `SEAT_COUNT_MISMATCH` | Layout ≠ aircraft capacities (`fieldErrors` has per-cabin diff) |
| 400 | `TOO_MANY_SEATS` | More than 9 seats in one hold |
| 403 | `ACCESS_DENIED` | Wrong role, aircraft / flight of another airline |
| 404 | `SEAT_MAP_NOT_FOUND`, `SEAT_INSTANCE_NOT_FOUND`, `SEAT_INSTANCES_NOT_GENERATED` | Missing (or not yours) |
| 404 | `FLIGHT_INSTANCE_NOT_FOUND`, `AIRCRAFT_NOT_FOUND`, `AIRLINE_NOT_FOUND` | Downstream 404 |
| 409 | `SEATS_UNAVAILABLE` | Hold lost the race; nothing held |
| 409 | `HOLD_LOST` | Confirm after the seat was taken; nothing confirmed |
| 409 | `SEAT_LOCK_CONTENTION` | Lock timeout / deadlock victim (safety net); retry |
| 409 | `SEAT_MAP_ALREADY_EXISTS`, `SEAT_MAP_IN_USE` | One map per aircraft; immutable once used |
| 409 | `SEAT_NOT_AVAILABLE_TO_BLOCK`, `SEAT_NOT_BLOCKED` | Wrong state for block/unblock |
| 409 | `AIRLINE_NOT_APPROVED`, `FLIGHT_INSTANCE_NOT_SELLABLE`, `FLIGHT_ALREADY_DEPARTED` | Business state |
| 503 | `AIRLINE_SERVICE_UNAVAILABLE`, `FLIGHT_SERVICE_UNAVAILABLE`, `DEPENDENCY_UNAVAILABLE` | Dependency down or timed out |

---

## 13. Configuration

```yaml
server.port: 5007
spring.application.name: seat-service
spring.datasource.url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_seat_db}?createDatabaseIfNotExist=true...

seat:
  hold-ttl: 10m              # hold duration (booking-service owns the user-facing deadline)
  max-seats-per-hold: 9
  sweeper:
    enabled: true
    interval: 60s
    grace: 5m                # keep hold_ref after expiry so late payments can still confirm
```

---

## 14. Testing — including the 100-thread race

```bash
# DB_PASSWORD in the environment enables the MySQL race tests; without it they are skipped
./mvnw -pl services/seat-service test
```

| Test class | Kind | What it proves |
|---|---|---|
| `SeatLayoutGeneratorTest` | unit | 3-3 and 2-4-2 seat types, extra legroom rows, sort order; rejects `I`, duplicate letters, lowercase, overlapping rows |
| `SeatHoldServiceImplTest` | unit (mocks) | Seats claimed in ascending id order; first failure aborts the rest; 10 seats rejected before any SQL; confirm detects a lost hold; repeated confirm is idempotent |
| `SeatHoldConcurrencyTest` | **real MySQL** | see below |

**`SeatHoldConcurrencyTest`** runs against a throwaway `airlinq_seat_test_db` (schema created and dropped by the test):

| Test | Setup | Assertion |
|---|---|---|
| `hundredUsersRaceForOneSeatExactlyOneWins` | 100 threads released by one latch, same seat | exactly 1 success, 99 `SEATS_UNAVAILABLE`, row held by the winner |
| `overlappingMultiSeatHoldsAreAllOrNothingAndNeverDeadlock` | 60 threads, 5 overlapping seat sets in conflicting orders | every winner holds **all** its seats, no loser holds **any**, no seat held twice, **no new InnoDB deadlock** |
| `expiredHoldIsFreeImmediatelyWithoutTheSweeper` | seat HELD with `held_until` in the past, sweeper disabled | a new hold succeeds |
| `concurrentDuplicateConfirmsAllSucceedAndBookOnce` | 10 threads confirm the same hold | all 10 succeed; seats moved to BOOKED exactly once |

Result: **12 tests, 0 failures**, stable over repeated runs (the 100-thread race takes about 1.5 s locally).

**Manual end-to-end check (Postman):**
1. Owner: `POST /api/seat-maps` with counts that don't match → 400 with per-cabin diff; fix → 201.
2. Owner: `POST /api/seat-instances/generate` twice → second returns `alreadyGenerated: true`.
3. Direct to :5007: `POST /internal/seat-instances/hold` for seats X, Y with ref `BKG-000001` → 200.
4. Same seats with ref `BKG-000002` → 409 listing X and Y.
5. Repeat step 3 → 200 (idempotent, extends hold).
6. `confirm` → 200; `confirm` again → 200 with `affectedSeats: 0`.
7. Via gateway `:8080/internal/...` → not routed.

---

## 15. Interview talking points

- **"How do you prevent double booking?"** One conditional UPDATE per seat; rows affected decides the winner (§6.3). Compare with optimistic, pessimistic and Redis locks (§6.2) and say why you chose this.
- **"A family books 3 seats and one is taken."** One transaction, rollback undoes partial claims (§6.4).
- **"Can two bookings deadlock?"** Not with ascending-id lock order; proven by the 60-thread test reading InnoDB status (§6.5).
- **"What if the cleanup job dies?"** Nothing breaks: lazy expiry in the WHERE clause (§6.6).
- **"Payment arrives 30 s after the hold expired."** Confirm ignores expiry if the hold reference is still yours; grace period on the sweeper (§6.7).
- **"The confirm call timed out. Retry?"** Yes, every operation is idempotent by hold reference (§6.8).
- **"How do you stop a bot from holding every seat?"** Holds are internal-only; booking-service applies business rules first (§7).
- **"How did you test it?"** 100 threads on real InnoDB, not mocks; the real DB even caught a reserved-word bug (§9, §14).

---

## 16. Known limitations and next steps

| Limitation | Next step |
|---|---|
| `/internal/**` trusts the network | mTLS / service tokens + network policy |
| Availability is computed by scanning a flight's rows | Fine for ~400 seats; cache or counters if needed |
| Pricing doesn't read load factor yet | Seat-service backed `LoadFactorProvider` (deferred-optimizations list) |
| Aircraft swap after generation not handled | Re-generation with seat re-assignment (operations feature) |
| No per-user hold limits | Enforced in booking-service (max active bookings per user) |
| `ddl-auto: update` | Flyway migrations (platform-wide) |
