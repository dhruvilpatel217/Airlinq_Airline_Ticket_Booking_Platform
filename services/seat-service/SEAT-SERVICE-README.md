# AirLinq — Seat Service (Seat Maps, Seat Inventory & Concurrent Seat Holds)

> Port: **5007** · Database: **airlinq_seat_db** · Registers with: **Eureka (8761)** · Public API through: **API Gateway (8080)** · Internal API: **booking-service only**

The invariant this service guarantees: **two customers never get the same seat** — not when they click the same seat in the same millisecond, not when a request is retried after a timeout, and not when a payment arrives after the hold expired.

A naive `findById -> if AVAILABLE -> set HELD -> save` lets two concurrent requests both read `AVAILABLE` and both win. This service uses **atomic conditional updates, all-or-nothing transactions, a global lock order, and lazy expiry**, verified against real MySQL with 100 concurrent threads.

---

## Table of Contents

1. [Scope](#1-scope)
2. [High Level Design (HLD)](#2-high-level-design-hld)
3. [Seat map, seat and seat instance model](#3-seat-map-seat-and-seat-instance-model)
4. [Seat status lifecycle](#4-seat-status-lifecycle)
5. [Concurrency design](#5-concurrency-design)
6. [Authorization and trust boundary](#6-authorization-and-trust-boundary)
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
| Seat map creation | Airline owner | From a compact layout spec; per-cabin seat counts must match airline-service capacities |
| Seat instance generation | Airline owner | One seat instance per seat per flight instance; idempotent |
| Seat selection view | Any authenticated user | Effective status of every seat on a flight |
| Availability / load factor | Any authenticated user | Per cabin: total, available, held, booked, blocked |
| Block / unblock a seat | Airline owner | Take a seat out of sale |
| Hold / confirm / release / cancel | booking-service only | Inventory side of the booking saga |
| Expired-hold cleanup | Scheduler | Housekeeping only; not needed for correctness |

Not owned here: bookings, passengers and payment (booking / payment services); prices (pricing-service).

| Direction | Service | Purpose |
|---|---|---|
| Calls | airline-service | Caller's airline (`GET /api/airline/admin`); aircraft owner and cabin capacities (`GET /api/aircraft/{id}`) |
| Calls | flight-ops-service | Flight instance owner, aircraft, status, departure (`GET /api/flight-instance/{id}`) |
| Called by | booking-service | `GET /api/seat-instances/flight-instance/{id}`; `POST /internal/seat-instances/hold \| confirm \| release \| cancel` |

---

## 2. High Level Design (HLD)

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

**Setup (owner):** `POST /api/seat-maps` turns a layout spec into N seats (checked against aircraft capacities); `POST /api/seat-instances/generate` copies every seat of the aircraft's map into N `AVAILABLE` seat instances for one flight instance.

**Booking saga steps (driven by booking-service):**

```text
1. hold     {flightInstanceId, seatInstanceIds, holdRef = bookingRef, userId}
            all seats HELD until now + hold-ttl, or 409 SEATS_UNAVAILABLE and nothing held
2. confirm  {holdRef, seatInstanceIds}   payment succeeded        HELD   -> BOOKED
3. release  {holdRef}                    abandoned / failed       HELD   -> AVAILABLE
4. cancel   {holdRef}                    booking cancelled later  BOOKED -> AVAILABLE
```

---

## 3. Seat map, seat and seat instance model

| Entity | Granularity | Example | Lifetime |
|---|---|---|---|
| `SeatMap` | One per aircraft | "A320 two-class", 168 seats | Deletable only until seat instances exist |
| `Seat` | One per physical seat | 14C, ECONOMY, AISLE | Owned by the map (cascade) |
| `SeatInstance` | One per seat per flight instance | 14C on AQ101 2026-03-01, HELD | The unit of inventory |

This mirrors flight-ops (*Flight -> Schedule -> Instance*): the template is defined once and the sellable unit is generated per dated flight.

**Layout spec.** Each cabin section is described compactly instead of seat by seat:

```json
{ "cabinClass": "ECONOMY", "firstRow": 10, "lastRow": 39, "layout": "ABC-DEF", "extraLegroomRows": [10, 25] }
```

- `-` is an aisle; up to 4 seat groups per row (`"AB-DEFG-HK"` is a 2-4-2 wide-body).
- Allowed letters `A`–`H`, `J`, `K` (upper case; `I` is skipped as airlines do); no duplicate letters; rows 1–99; sections must not overlap; extra-legroom rows must lie inside their section.
- Seat type is derived from position: first/last seat of the row = `WINDOW`, first/last seat of a group = `AISLE`, otherwise `MIDDLE`.

**Cross-service invariant.** Generated seats per cabin must equal the cabin capacities registered for the aircraft in airline-service; otherwise `400 SEAT_COUNT_MISMATCH` with a per-cabin diff in `fieldErrors` (e.g. `"ECONOMY": "expected 156, layout has 150"`).

**Seat instances copy seat details** (number, row, cabin, type, extra legroom), so the seat-selection view and the hold path read one table through one index, without joins.

---

## 4. Seat status lifecycle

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

- Every arrow is one conditional `UPDATE` whose `WHERE` states the allowed source state. An illegal or concurrent transition matches 0 rows; nothing is half-applied. Every transition increments `version`.
- **Effective status:** a `HELD` row whose `held_until` has passed is reported and treated as `AVAILABLE` (it can be held or blocked again).
- `confirm` clears `held_until` but keeps `hold_ref`, so `cancel` can later find the booked seats by booking reference.

---

## 5. Concurrency design

### 5.1 Approach

| Option | Verdict |
|---|---|
| **Conditional UPDATE** (used) | Check and write in one atomic statement; one round trip; no extra infrastructure; losers fail fast |
| Optimistic lock (`@Version` read-then-write) | Correct, but needs a read and a retry loop; on a hot seat most attempts are wasted |
| Pessimistic lock (`SELECT ... FOR UPDATE`) | Correct, but holds locks across application code |
| Distributed lock (Redis `SET NX`) | Extra infrastructure and failure modes; the database is already the source of truth |

### 5.2 The hold statement

```sql
UPDATE seat_instances
   SET status='HELD', hold_ref=:ref, held_by_user_id=:user, held_until=:until, version=version+1
 WHERE id = :id AND flight_instance_id = :flight
   AND (   status = 'AVAILABLE'
        OR (status = 'HELD' AND held_until <= :now)                            -- lazy expiry
        OR (status = 'HELD' AND hold_ref = :ref AND held_by_user_id = :user))  -- idempotent retry
```

InnoDB takes an exclusive row lock for the `UPDATE` and evaluates the `WHERE` against the latest committed row. If T2 targets the seat T1 is updating, T2 waits for T1 to commit, re-reads the row, sees `HELD`, and matches 0 rows. "Rows affected = 1" means the caller won.

### 5.3 All-or-nothing for groups

All claims of one hold run in one transaction. The first claim that matches 0 rows throws, and the rollback undoes the claims already made. The caller gets `409 SEATS_UNAVAILABLE` with `fieldErrors` mapping each taken seat id to `"<seatNumber>:<status>"` (or `NOT_FOUND` for ids not on that flight).

### 5.4 No deadlocks: global lock order

Seat ids are de-duplicated and sorted ascending before claiming, so overlapping holds always lock shared rows in the same order and a wait-for cycle cannot form. If a lock failure (`PessimisticLockingFailureException`) still occurs during a hold, it is reported as `SEATS_UNAVAILABLE` and nothing is held. The concurrency test reads `SHOW ENGINE INNODB STATUS` before and after a 60-thread race of overlapping holds in conflicting orders and asserts no new deadlock was recorded.

### 5.5 Lazy expiry

Holds last `seat.hold-ttl` (10 min). The hold statement itself treats an expired hold as free, so correctness never depends on a background job running on time. `ExpiredHoldSweeper` only tidies rows: every `interval` it runs one `UPDATE ... WHERE status='HELD' AND held_until < now - grace` (grace 5 min). Because that statement is idempotent, running it on several instances at once is harmless; no distributed scheduler lock is needed.

### 5.6 Late payment

`confirm` matches `hold_ref = :ref AND status = 'HELD'` and deliberately **ignores expiry**: if nobody else took the seat, a payment that lands after `held_until` still gets it. If another hold took the seat, `hold_ref` differs, the confirm fails with `409 HOLD_LOST`, nothing is confirmed, and booking-service must re-hold or refund. The sweeper's grace period keeps `hold_ref` intact long enough for this window.

### 5.7 Idempotent saga steps

| Operation | Retry with same `holdRef` |
|---|---|
| hold | Succeeds again (same `userId`) and extends `held_until` |
| confirm | Succeeds; the update runs first, then the service counts seats `BOOKED` under this ref, so a repeat returns `affectedSeats: 0` instead of failing |
| release / cancel | Succeeds with `affectedSeats: 0` |

booking-service calls these over the network and cannot tell whether a timed-out call landed, so it retries blindly.

### 5.8 Generation race

Two concurrent `generate` calls can both see 0 rows and both insert. `UNIQUE (flight_instance_id, seat_id)` rejects the second batch, and the service answers `alreadyGenerated: true`.

---

## 6. Authorization and trust boundary

| Path | Routed by gateway | Caller | Authentication |
|---|---|---|---|
| `/api/seat-maps/**`, `/api/seat-instances/**` | Yes | Clients | Gateway JWT -> `X-User-*` headers -> `HeaderAuthenticationFilter`; writes need `AIRLINE_OWNER` (`@PreAuthorize`) |
| `/internal/seat-instances/**` | **No** | booking-service via Eureka | `permitAll` in `SecurityConfig`; `userId` in the body |

Holds are internal-only: if customers could call `hold` directly, a script could hold every seat on a flight without creating a booking. `userId` travels in the body because booking-service also calls `release` / `cancel` from scheduled jobs that have no end-user request.

Service-level rules on the public API:

- **Seat map create:** the aircraft must belong to the caller's airline (else `403`). **Delete:** own map only (`404`), refused once seat instances exist (`SEAT_MAP_IN_USE`).
- **Generate:** airline `APPROVED`; flight instance owned, `SCHEDULED`/`DELAYED` and departing in the future; the aircraft's seat map must belong to the same airline.
- **Block / unblock:** the conditional `UPDATE` includes `airline_id`, so another airline's seat is a `404`.
- **Reads** are open to any authenticated user; `hold_ref` and the holder are never exposed.

---

## 7. Database schema

**`seat_maps`** — `id`, `airline_id`, `aircraft_id`, `name`, `total_seats`, `created_at`; `UNIQUE uk_seat_map_aircraft (aircraft_id)`, `INDEX idx_seat_map_airline (airline_id)`.

**`seats`** — `id`, `seat_map_id` (FK), `seat_number`, `seat_row`, `column_letter`, `cabin_class`, `seat_type`, `extra_legroom`; `UNIQUE uk_seat_map_number (seat_map_id, seat_number)`.

**`seat_instances`**

| Column | Notes |
|---|---|
| `id` | PK; also the global lock order |
| `flight_instance_id`, `airline_id`, `seat_map_id`, `seat_id` | Scope and provenance |
| `seat_number`, `seat_row`, `cabin_class`, `seat_type`, `extra_legroom` | Copied from `seats` |
| `status` | AVAILABLE / HELD / BOOKED / BLOCKED |
| `hold_ref` (≤ 64), `held_by_user_id`, `held_until` | Who holds the seat and until when |
| `version` | Incremented by every transition |
| `created_at`, `updated_at` | |

| Index | Serves |
|---|---|
| `UNIQUE uk_seat_instance_flight_seat (flight_instance_id, seat_id)` | Idempotent generation |
| `idx_seat_instance_flight_status (flight_instance_id, status)` | Seat-selection view, availability |
| `idx_seat_instance_status_held_until (status, held_until)` | Sweeper range scan |
| `idx_seat_instance_hold_ref (hold_ref)` | confirm / release / cancel by booking reference |

The row column is `seat_row`, not `row_number`: `ROW_NUMBER` is a reserved word in MySQL 8.

---

## 8. Package structure

```text
com.airlinq.seatservice
├── controller/   SeatMapController, SeatInstanceController, InternalSeatController
├── service/      SeatMapService, SeatInstanceService, SeatHoldService, AirlineOwnership (+ impl/)
├── repository/   SeatInstanceRepository (all conditional UPDATEs), SeatMapRepository
├── layout/       SeatLayoutGenerator (pure function)
├── scheduler/    ExpiredHoldSweeper
├── client/       AirlineClient, FlightClient
├── config/       SecurityConfig, HeaderAuthenticationFilter, FeignConfig, SeatProperties, ClockConfig
└── dto/, entity/, enums/, exception/, util/
```

`SeatHoldService` (internal, concurrency-critical) is separate from `SeatInstanceService` (setup and reads). All state transitions live in `SeatInstanceRepository`, so the concurrency rules are reviewable in one file. Remote calls run before any transaction opens; writes run inside a `TransactionTemplate`.

---

## 9. API contract

Public calls go through `http://localhost:8080` with `Authorization: Bearer <jwt>`. Gateway route: `lb://seat-service`, `Path=/api/seat-maps/**,/api/seat-instances/**`. Internal calls go directly to the service instance resolved through Eureka.

### 9.1 Seat maps

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/seat-maps` | Owner | Create from layout spec, `201` |
| `GET` | `/api/seat-maps/{id}` | Any | Map with per-cabin counts and all seats |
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

Succeeds only if the aircraft is registered with BUSINESS = 12 and ECONOMY = 156 seats (and no other cabins).

### 9.2 Seat instances (public)

| Method | Path | Role | Description |
|---|---|---|---|
| `POST` | `/api/seat-instances/generate` | Owner | `{ "flightInstanceId": 500 }` -> `{ flightInstanceId, seatMapId, totalSeats, created, alreadyGenerated }` |
| `GET` | `/api/seat-instances/flight-instance/{id}?cabinClass=` | Any | Seat-selection view, ordered by row and seat number |
| `GET` | `/api/seat-instances/flight-instance/{id}/availability` | Any | Counts and load factor per cabin |
| `GET` | `/api/seat-instances/{id}` | Any | One seat |
| `POST` | `/api/seat-instances/{id}/block` | Owner | AVAILABLE (or expired HELD) -> BLOCKED |
| `POST` | `/api/seat-instances/{id}/unblock` | Owner | BLOCKED -> AVAILABLE |

`loadFactor = (held + booked) / (total - blocked)`, rounded to 4 decimals; expired holds count as available.

```json
{ "flightInstanceId": 500,
  "cabins": [ { "cabinClass": "ECONOMY", "total": 156, "available": 120, "held": 6, "booked": 28, "blocked": 2, "loadFactor": 0.2208 } ] }
```

### 9.3 Internal (booking-service only)

| Method | Path | Body | Result |
|---|---|---|---|
| `POST` | `/internal/seat-instances/hold` | `{flightInstanceId, seatInstanceIds, holdRef, userId}` | `200 {holdRef, flightInstanceId, seats, heldUntil}` or `409 SEATS_UNAVAILABLE` |
| `POST` | `/internal/seat-instances/confirm` | `{holdRef, seatInstanceIds}` | `200 {holdRef, operation, affectedSeats}` or `409 HOLD_LOST` |
| `POST` | `/internal/seat-instances/release` | `{holdRef}` | `200 {holdRef, operation, affectedSeats}` (HELD -> AVAILABLE) |
| `POST` | `/internal/seat-instances/cancel` | `{holdRef}` | `200 {holdRef, operation, affectedSeats}` (BOOKED -> AVAILABLE) |

`holdRef` must match `^[A-Za-z0-9-]{6,64}$`; at most `seat.max-seats-per-hold` (9) distinct seats per hold.

```json
409 { "code": "SEATS_UNAVAILABLE", "message": "One or more seats are no longer available. No seat was held.",
      "fieldErrors": { "1043": "14C:HELD" } }
```

---

## 10. Error codes

| HTTP | Code | When |
|---|---|---|
| 400 | `VALIDATION_FAILED`, `MALFORMED_REQUEST` | Bad body or parameters |
| 400 | `INVALID_LAYOUT`, `DUPLICATE_SEAT_LETTER`, `INVALID_ROW_RANGE`, `OVERLAPPING_ROWS`, `EXTRA_LEGROOM_ROW_OUTSIDE_SECTION` | Invalid layout spec |
| 400 | `SEAT_COUNT_MISMATCH` | Layout does not match aircraft capacities (`fieldErrors` holds the per-cabin diff) |
| 400 | `TOO_MANY_SEATS` | More than `max-seats-per-hold` seats in one hold |
| 403 | `ACCESS_DENIED` | Wrong role, aircraft / flight instance of another airline, or downstream 401/403 |
| 404 | `SEAT_MAP_NOT_FOUND`, `SEAT_INSTANCE_NOT_FOUND`, `SEAT_INSTANCES_NOT_GENERATED` | Missing (or not the caller's) |
| 404 | `FLIGHT_INSTANCE_NOT_FOUND`, `AIRCRAFT_NOT_FOUND`, `AIRLINE_NOT_FOUND` | Downstream returned 404 |
| 409 | `SEATS_UNAVAILABLE` | Hold lost the race; nothing held |
| 409 | `HOLD_LOST` | Confirm after a seat was taken; nothing confirmed |
| 409 | `SEAT_LOCK_CONTENTION` | Lock timeout / deadlock victim outside the hold path; retry |
| 409 | `SEAT_MAP_ALREADY_EXISTS`, `SEAT_MAP_IN_USE` | One map per aircraft; not deletable once used |
| 409 | `SEAT_NOT_AVAILABLE_TO_BLOCK`, `SEAT_NOT_BLOCKED` | Wrong state for block / unblock |
| 409 | `AIRLINE_NOT_APPROVED`, `FLIGHT_INSTANCE_NOT_SELLABLE`, `FLIGHT_ALREADY_DEPARTED` | Business state |
| 409 | `CONSTRAINT_VIOLATION` | Any other database constraint violation |
| 503 | `AIRLINE_SERVICE_UNAVAILABLE`, `FLIGHT_SERVICE_UNAVAILABLE`, `DEPENDENCY_UNAVAILABLE` | Dependency failed, unreachable, or timed out |

---

## 11. Inter-service calls (Feign)

- `AirlineClient` (`airline-service`) and `FlightClient` (`flight-ops-service`) resolve through Eureka; `FeignRequestInterceptor` forwards `X-User-Id`, `X-User-Email`, `X-User-Role`.
- Timeouts: connect 3 s, read 3 s for both clients.
- `FeignConfig.errorDecoder`: downstream 404 -> `404` with a method-specific code; 401/403 -> `403 ACCESS_DENIED`; any other error status -> `503 <SERVICE>_UNAVAILABLE`; connection failure / timeout (`RetryableException`) -> `503 DEPENDENCY_UNAVAILABLE`.

---

## 12. Configuration

Datasource `jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_seat_db}`, `ddl-auto: update`, `open-in-view: false`. Eureka client `${EUREKA_URL:http://localhost:8761/eureka}` with `prefer-ip-address: true`; actuator exposes `health` and `info`.

```yaml
seat:
  hold-ttl: 10m
  max-seats-per-hold: 9
  sweeper:
    enabled: true            # ExpiredHoldSweeper is only registered when true
    interval: 60s            # fixed delay between sweeps
    grace: 5m                # keeps hold_ref after expiry so late payments can still confirm
```

---

## 13. Tests

12 tests. Run: `./mvnw -pl services/seat-service test` (the MySQL tests run only when `DB_PASSWORD` is set).

| Test class | Kind | What it proves |
|---|---|---|
| `SeatLayoutGeneratorTest` | Unit | 3-3 and 2-4-2 seat types, business section and extra-legroom rows; rejects `I`, duplicate letters, lowercase, overlapping rows |
| `SeatHoldServiceImplTest` | Unit (mocks) | Seats claimed in ascending id order; first unavailable seat aborts the hold; too many seats rejected before any SQL; confirm detects a lost hold; repeated confirm is idempotent |
| `SeatHoldConcurrencyTest` | Real MySQL (`airlinq_seat_test_db`, `ddl-auto=create-drop`) | See below |

| `SeatHoldConcurrencyTest` case | Setup | Assertion |
|---|---|---|
| `hundredUsersRaceForOneSeatExactlyOneWins` | 100 threads released by one latch, same seat | Exactly 1 success, 99 `SEATS_UNAVAILABLE`, row held by the winner |
| `overlappingMultiSeatHoldsAreAllOrNothingAndNeverDeadlock` | 60 threads, 5 overlapping seat sets in conflicting orders | Every winner holds all its seats, no loser holds any, no seat held twice, no new InnoDB deadlock |
| `expiredHoldIsFreeImmediatelyWithoutTheSweeper` | Seat HELD with `held_until` in the past, sweeper disabled | A new hold succeeds |
| `concurrentDuplicateConfirmsAllSucceedAndBookOnce` | 10 threads confirm the same hold | All 10 succeed; seats moved to BOOKED exactly once |
