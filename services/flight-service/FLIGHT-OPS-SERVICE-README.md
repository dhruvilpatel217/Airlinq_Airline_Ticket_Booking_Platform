# AirLinq — Flight Ops Service (Flights, Schedules & Flight Instances)

> Port: **5005** · Database: **airlinq_flightops_db** · Eureka service id: **flight-ops-service** · Exposed publicly only through: **API Gateway (8080)**

Flight Ops owns the route catalogue and the dated, bookable flights the rest of the platform works against. An airline owner defines a **Flight** (route), attaches one or more recurring **FlightSchedules**, and explicitly generates **FlightInstances**, one per operating date. Pricing, Seat and Booking all key their data on a `flightInstanceId` from this service.

---

## Table of Contents

1. [Scope](#1-scope)
2. [High Level Design (HLD)](#2-high-level-design-hld)
3. [Flight, schedule and instance model](#3-flight-schedule-and-instance-model)
4. [Timezone handling](#4-timezone-handling)
5. [Authorization model](#5-authorization-model)
6. [Flight instance status lifecycle](#6-flight-instance-status-lifecycle)
7. [Domain model](#7-domain-model)
8. [Low Level Design (LLD)](#8-low-level-design-lld)
9. [Database schema](#9-database-schema)
10. [Inter-service calls (Feign)](#10-inter-service-calls-feign)
11. [Instance generation algorithm](#11-instance-generation-algorithm)
12. [API contract](#12-api-contract)
13. [API consumed by other services](#13-api-consumed-by-other-services)
14. [Error handling](#14-error-handling)
15. [Configuration and deployment](#15-configuration-and-deployment)

---

## 1. Scope

| Capability | Actor | Notes |
|---|---|---|
| Flight (route) management | Airline owner | Airline + origin + destination + default aircraft; no dates |
| Schedule management | Airline owner | Operating days, local departure/arrival times, validity window |
| Instance generation | Airline owner | Expands a schedule into dated instances; idempotent |
| Instance search and detail | Any authenticated user | Paged search by route, date, airline, status |
| Status changes | Airline owner / system admin | Flight `ACTIVE`/`INACTIVE`; instance lifecycle (§6) |

**Not owned here:** fares and baggage (Pricing), seats (Seat), bookings (Booking).

**Dependencies:** Airline Service (owner's airline, approval status, aircraft ownership) and Location Service (airport existence, active flag, IANA timezone).

---

## 2. High Level Design (HLD)

### 2.1 Position in the platform

```
                        Client
                          |
                   API Gateway :8080
                          |
        +-----------------+-----------------+
        v                 v                 v
  Airline Service   Flight Ops :5005   Location Service
      :5002  <------- Feign | Feign ------->  :5004
                            |
                   MySQL: airlinq_flightops_db
                            ^
                            | Feign: GET /api/flight-instance/{id}
              +-------------+-------------+
           Pricing        Seat         Booking
            :5006         :5007         :5003
```

### 2.2 Create-flight flow

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant G as API Gateway
    participant F as Flight Ops
    participant AL as Airline Service
    participant LO as Location Service
    participant DB as MySQL

    O->>G: POST /api/flight (Bearer token)
    G->>F: forward + X-User-Id / X-User-Email / X-User-Role
    F->>F: @Valid, origin != destination (else 400 INVALID_ROUTE)
    F->>AL: GET /api/airline/admin (caller's own airline)
    alt status != APPROVED
        F-->>O: 409 AIRLINE_NOT_APPROVED
    end
    F->>AL: GET /api/aircraft/{defaultAircraftId}
    alt aircraft belongs to another airline
        F-->>O: 403 (AIRCRAFT_NOT_OWNED)
    end
    F->>LO: GET /api/airport/{originId}
    F->>LO: GET /api/airport/{destinationId}
    alt airport inactive
        F-->>O: 409 AIRPORT_NOT_ACTIVE
    end
    F->>DB: exists(airlineId, flightNumber)? else INSERT flights
    F-->>O: 201 FlightResponse (with airline + airport summaries)
```

Local checks run first, then the airline/aircraft checks, then the two airport lookups. The airline id is always resolved from the caller's token via Airline Service and never accepted in the request body.

### 2.3 Generate-instances flow

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant F as Flight Ops
    participant AL as Airline Service
    participant LO as Location Service
    participant DB as MySQL

    O->>F: POST /api/flight-instance {scheduleId, fromDate, toDate}
    F->>DB: findById(scheduleId)
    F->>AL: GET /api/airline/admin (ownership check)
    F->>F: validate range (<= 400 days, inside validFrom..validTo)
    F->>LO: GET /api/airport/{origin}, /api/airport/{destination} (once each)
    F->>F: candidate dates = days in range matching operatingDays
    F->>DB: findByScheduleIdAndFlightDateIn(candidates)
    F->>F: compute departureUtc / arrivalUtc / duration for new dates
    F->>DB: saveAll(new instances, status SCHEDULED)
    F-->>O: 201 {scheduleId, generated, skipped, rangeDays}
```

### 2.4 Search flow

```mermaid
sequenceDiagram
    participant C as Client
    participant F as Flight Ops
    participant DB as MySQL

    C->>F: POST /api/flight-instance/search {originAirportId, destinationAirportId, date, ...}
    F->>DB: JPA Specification query, sorted by departureUtc, paged
    DB-->>F: matching instances
    F-->>C: PageResponse<FlightInstanceResponse>
```

The search path makes no remote calls. Everything it filters on and returns (airline/aircraft/airport ids, flight number, both airport timezones, UTC times) is denormalised onto `flight_instances` at generation time.

---

## 3. Flight, schedule and instance model

```
Flight              "6E-2341: BOM -> DEL, default aircraft 5"
  | 1..N             (route; no dates or times)
  v
FlightSchedule      "dep 06:00 local, arr 08:15 local, Mon/Wed/Fri, 2026-10-01..2027-03-31"
  | 1..N             (recurring template)
  v
FlightInstance      "6E-2341 on 2026-10-05, 00:30Z -> 02:45Z, SCHEDULED"
                     (one bookable flight on one date)
```

- **Three levels instead of "a flight has a date"**: a route can carry several schedules (e.g. different weekday/weekend timings, seasonal windows), and each schedule change or instance cancellation is a local change rather than an edit across thousands of rows.
- **Schedule as data, not a loop**: the schedule describes "every Monday for six months" once; generation materialises it.
- **Generation is explicit**: creating a schedule produces nothing bookable. `POST /api/flight-instance` materialises instances for a chosen window, and can be re-run safely to extend that window (§11).

---

## 4. Timezone handling

Schedules are entered in local time: departure in the **origin** airport's zone, arrival in the **destination** airport's zone. Airports carry an IANA zone id (e.g. `Asia/Kolkata`) in Location Service.

| `FlightInstance` field | Type | Meaning |
|---|---|---|
| `flightDate` | `LocalDate` | Operating date in the origin's local calendar |
| `originTimezone` / `destinationTimezone` | `String` | IANA ids copied from Location Service at generation |
| `departureUtc` / `arrivalUtc` | `Instant` | Computed; the source of truth for all comparisons and sorting |
| `durationMinutes` | `Integer` | `Duration.between(departureUtc, arrivalUtc)` |

Computation at generation time:

```java
Instant departure = ZonedDateTime.of(date, schedule.getDepartureTime(),
        ZoneId.of(origin.getTimezone())).toInstant();
Instant arrival = ZonedDateTime.of(date.plusDays(schedule.getArrivalDayOffset()),
        schedule.getArrivalTime(), ZoneId.of(destination.getTimezone())).toInstant();
long duration = Duration.between(departure, arrival).toMinutes();
if (duration <= 0) throw new InvalidScheduleException("INVALID_SCHEDULE_TIMING");
```

- **`arrivalDayOffset`** (`-1..3`) on the schedule states which calendar day the arrival falls on relative to departure. It cannot be inferred from two `LocalTime` values (long-haul flights and date-line crossings), so it is explicit input; a non-positive computed duration rejects the whole generation batch.
- **IANA zones, not fixed offsets**, so DST transitions are handled by `java.time`.
- **Storage in UTC**: the JDBC URL pins `serverTimezone=UTC`. Responses add `departureLocal` / `arrivalLocal` (ISO zoned strings) computed from the stored UTC instant and the stored zone ids, so no remote call is needed to render local times.
- **Search by date** matches `flightDate` exactly, i.e. the origin-local calendar date.

---

## 5. Authorization model

The gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`. `HeaderAuthenticationFilter` turns these into a Spring `Authentication` (principal = user id, authority = `ROLE_<role>`). Every endpoint requires authentication (except `/actuator/health`, `/actuator/info`); roles are enforced in this service with `@PreAuthorize`.

| Endpoint | Role (`@PreAuthorize`) | Service-level rule |
|---|---|---|
| `POST /api/flight` | `AIRLINE_OWNER` | Airline `APPROVED`; aircraft belongs to it; both airports active |
| `GET /api/flight/airline` | `AIRLINE_OWNER` | Caller's active flights |
| `PUT` / `DELETE /api/flight/{id}` | `AIRLINE_OWNER` | Flight must belong to caller's airline (else 404) |
| `POST /api/flight/status/{id}` | `AIRLINE_OWNER`, `SYSTEM_ADMIN` | Owner: own flight; admin: any flight |
| `POST /api/schedule`, `PUT`/`DELETE /api/schedule/{id}`, `GET /api/schedule/airline` | `AIRLINE_OWNER` | Airline `APPROVED`; flight/schedule must belong to caller (else 404) |
| `POST /api/flight-instance` | `AIRLINE_OWNER` | Schedule's flight must belong to caller (else 403) |
| `POST /api/flight-instance/status/{id}`, `PUT /api/flight-instance/{id}` | `AIRLINE_OWNER` (+ `SYSTEM_ADMIN` on `/status`) | Owner: own instance; admin bypasses ownership |
| `DELETE /api/flight-instance/{id}` | `AIRLINE_OWNER` | Own instance |
| `GET /api/flight/{id}`, `GET /api/schedule/{id}`, `GET /api/flight-instance/{id}`, `GET /api/flight-instance/bulk`, `POST /api/flight-instance/search` | any authenticated | Read-only, no ownership filter |

**Ownership check.** `airlineId` on `Flight` is a plain `Long` referencing another database, so ownership cannot be a JPA relationship path. The service resolves the caller's airline with `GET /api/airline/admin` (headers propagated) and compares ids: flights via `findByIdAndAirlineIdAndActiveTrue`, schedules via `schedule.flight.airlineId`, instances via the denormalised `instance.airlineId`.

---

## 6. Flight instance status lifecycle

```mermaid
stateDiagram-v2
    [*] --> SCHEDULED: generate
    SCHEDULED --> DELAYED
    SCHEDULED --> BOARDING
    SCHEDULED --> CANCELLED
    DELAYED --> BOARDING
    DELAYED --> CANCELLED
    BOARDING --> DEPARTED
    BOARDING --> CANCELLED
    DEPARTED --> ARRIVED
    ARRIVED --> [*]
    CANCELLED --> [*]
```

| From | Allowed to |
|---|---|
| `SCHEDULED` | `BOARDING`, `DELAYED`, `CANCELLED` |
| `DELAYED` | `BOARDING`, `CANCELLED` |
| `BOARDING` | `DEPARTED`, `CANCELLED` |
| `DEPARTED` | `ARRIVED` |
| `ARRIVED`, `CANCELLED` | terminal |

The transition map lives on the enum (`FlightInstanceStatus.canTransitionTo`); illegal transitions return `409 INVALID_STATUS_TRANSITION`. Search excludes `CANCELLED` instances unless a `status` filter is given.

**Delete vs cancel.** `DELETE /api/flight-instance/{id}` is a hard delete, allowed only while the instance is `SCHEDULED` and departs in the future (`409 INSTANCE_DELETE_BLOCKED` otherwise). Instances already visible to search are expected to be cancelled instead.

Flight status (`ACTIVE`/`INACTIVE`) is a free toggle; schedules cannot be created or updated against an `INACTIVE` flight (`409 FLIGHT_NOT_ACTIVE`).

---

## 7. Domain model

### 7.1 Flight (`flights`)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK, identity |
| `airlineId` | Long | Airline Service id; no FK |
| `flightNumber` | String(10) | Trimmed and upper-cased; unique per airline |
| `originAirportId`, `destinationAirportId` | Long | Location Service ids |
| `defaultAircraftId` | Long | Airline Service id; the only field `PUT` can change |
| `status` | `FlightStatus` | `ACTIVE` / `INACTIVE` |
| `active` | boolean | Soft-delete flag |
| `createdAt` / `updatedAt` | LocalDateTime | `@PrePersist` / `@PreUpdate` |

### 7.2 FlightSchedule (`flight_schedules`)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `flight` | `@ManyToOne(LAZY)` | FK `flight_id` |
| `aircraftId` | Long | Defaults to the flight's `defaultAircraftId` when omitted; ownership checked |
| `departureTime` / `arrivalTime` | LocalTime | Origin-local / destination-local |
| `arrivalDayOffset` | int | `-1..3` |
| `operatingDays` | `Set<DayOfWeek>` | `@ElementCollection(EAGER)` in `schedule_operating_days` |
| `validFrom` / `validTo` | LocalDate | `validTo` must not precede `validFrom` |
| `status` | `ScheduleStatus` | `ACTIVE` / `INACTIVE`; delete sets `INACTIVE` |
| `createdAt` / `updatedAt` | LocalDateTime | |

### 7.3 FlightInstance (`flight_instances`)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `schedule` | `@ManyToOne(LAZY)` | FK `schedule_id` |
| `flightNumber` | String(10) | Denormalised from flight |
| `flightDate` | LocalDate | Origin-local date |
| `originAirportId`, `destinationAirportId` | Long | Denormalised |
| `originTimezone`, `destinationTimezone` | String(64) | Denormalised from Location Service |
| `airlineId`, `aircraftId` | Long | Denormalised (aircraft from the schedule) |
| `departureUtc`, `arrivalUtc` | Instant | Computed (§4) |
| `durationMinutes` | Integer | Computed |
| `status` | `FlightInstanceStatus` | §6 |
| `createdAt` / `updatedAt` | LocalDateTime | |

### 7.4 Why `FlightInstance` is denormalised

Instances are written once (generation) and read by every search and by Pricing, Seat and Booking. Copying the filter fields and the two timezones onto the row keeps search a single-table query with no joins and no Feign calls, and lets the detail endpoint compute local times without calling Location Service. The trade-off is that a later change to an airport's timezone does not propagate to already-generated instances.

---

## 8. Low Level Design (LLD)

```
services/flight-service/src/main/java/com/airlinq/flightservice/
├── FlightServiceApplication.java        // @EnableFeignClients
├── config/      SecurityConfig, HeaderAuthenticationFilter,
│                FeignConfig (error decoder), FeignRequestInterceptor
├── client/      AirlineClient, LocationClient, dto/ (ignoreUnknown copies)
├── controller/  FlightController, ScheduleController, FlightInstanceController
├── service/     FlightService, ScheduleService, FlightInstanceService
│   └── impl/    FlightServiceImpl, ScheduleServiceImpl,
│                FlightInstanceServiceImpl (generation, search, status, delete)
├── repository/  FlightRepository, FlightScheduleRepository, FlightInstanceRepository
│   └── specification/FlightInstanceSpecification   // search predicates
├── entity/      Flight, FlightSchedule, FlightInstance
├── enums/       FlightStatus, ScheduleStatus, FlightInstanceStatus (transition map)
├── dto/         request/, response/
├── util/        CurrentUser (id, isAdmin, requireId)
└── exception/   GlobalExceptionHandler, InvalidScheduleException,
                 InvalidStateTransitionException, RemoteServiceException, ...
```

Ownership-scoped lookups are derived queries (`findByIdAndAirlineIdAndActiveTrue`, `findByFlight_AirlineIdAndStatus`); generation's idempotency check is `findByScheduleIdAndFlightDateIn`, and delete guards use `existsByFlightId` / `existsByScheduleId`.

`FlightInstanceSpecification` composes optional predicates (`origin`, `destination`, `airline`, `date`, `status`, `notCancelled`); a null filter contributes `cb.conjunction()`.

Write operations are annotated `@Transactional` (`jakarta.transaction`); the Feign lookups in create/generate run inside that transaction before the local write.

---

## 9. Database schema

The schema is created by Hibernate (`ddl-auto: update`) from the entities.

| Table | Key / constraints |
|---|---|
| `flights` | PK `id`; `UNIQUE uk_flight_airline_number (airline_id, flight_number)` |
| `flight_schedules` | PK `id`; FK `flight_id -> flights.id` |
| `schedule_operating_days` | `(schedule_id, day_of_week)`; FK `schedule_id -> flight_schedules.id`; `day_of_week` stored as enum name (`MONDAY`..`SUNDAY`) |
| `flight_instances` | PK `id`; FK `schedule_id -> flight_schedules.id`; `UNIQUE uk_instance_schedule_date (schedule_id, flight_date)` |

- `uk_flight_airline_number`: flight numbers are unique per airline, not globally.
- `uk_instance_schedule_date`: database-level guarantee that generation never creates two instances of one schedule on one date, backing the application-level skip of existing dates.
- Enums are stored as strings (`@Enumerated(STRING)`).
- No secondary indexes are declared beyond the unique constraints and the FKs.

---

## 10. Inter-service calls (Feign)

```java
@FeignClient(name = "airline-service", configuration = FeignConfig.class)
public interface AirlineClient {
    @GetMapping("/api/airline/{id}")    AirlineResponse getAirlineById(@PathVariable("id") Long id);
    @GetMapping("/api/airline/admin")   AirlineResponse getOwnAirline();
    @GetMapping("/api/aircraft/{id}")   AircraftResponse getAircraftById(@PathVariable("id") Long id);
}

@FeignClient(name = "location-service", configuration = FeignConfig.class)
public interface LocationClient {
    @GetMapping("/api/airport/{id}")    AirportResponse getAirportById(@PathVariable("id") Long id);
}
```

| Concern | Implementation |
|---|---|
| Discovery | Client names resolve through Eureka + Spring Cloud LoadBalancer |
| Identity propagation | `FeignRequestInterceptor` copies `X-User-Id`, `X-User-Email`, `X-User-Role` from the inbound request, so `GET /api/airline/admin` returns the caller's airline |
| Timeouts | `connectTimeout` 3000 ms; `readTimeout` 3000 ms for `airline-service` and `location-service` (default client 5000 ms) |
| Error decoding | `FeignConfig` error decoder maps every non-2xx response to `RemoteServiceException`, code chosen from the Feign method key: `LOCATION_SERVICE_UNAVAILABLE` for `LocationClient`, otherwise `AIRLINE_SERVICE_UNAVAILABLE` -> HTTP 503 |
| Response DTOs | Local copies with `@JsonIgnoreProperties(ignoreUnknown = true)`; aircraft ownership reads `airlineId` or nested `airline.id` |

Because the decoder treats all non-2xx responses alike, a 404 from Location Service (unknown airport id) also surfaces as `503 LOCATION_SERVICE_UNAVAILABLE`; the `*_AIRPORT_NOT_FOUND` codes apply when a 2xx response has no body/id.

Remote calls per operation:

| Operation | Calls |
|---|---|
| Create flight | `getOwnAirline`, `getAircraftById`, `getAirportById` x2 |
| Update flight | `getOwnAirline`, `getAircraftById` |
| Create/update schedule | `getOwnAirline`, `getAircraftById` |
| Generate instances | `getOwnAirline` (skipped for admin), `getAirportById` x2, resolved once outside the date loop |
| Search, get by id, bulk | none |

---

## 11. Instance generation algorithm

Implemented in `FlightInstanceServiceImpl.generate`, one `@Transactional` unit.

```
schedule = findById(scheduleId)                  // 404 SCHEDULE_NOT_FOUND
check caller's airline == schedule.flight.airlineId   // 403 NOT_YOUR_SCHEDULE
rangeDays = days(fromDate..toDate inclusive)
reject toDate < fromDate                         // 400 INVALID_GENERATION_RANGE
reject rangeDays > 400                           // 400 GENERATION_RANGE_TOO_LARGE
reject range outside [validFrom, validTo]        // 400 RANGE_OUTSIDE_SCHEDULE_VALIDITY

origin, dest = LocationClient.getAirportById(...) // once each; must be active
candidates   = dates in range whose dayOfWeek is in operatingDays
existing     = findByScheduleIdAndFlightDateIn(scheduleId, candidates)

for date in candidates - existing:
    compute departureUtc, arrivalUtc, duration (§4)
    if duration <= 0: throw INVALID_SCHEDULE_TIMING   // whole batch rolls back
    build FlightInstance(status = SCHEDULED, denormalised fields)

saveAll(newInstances)
return { scheduleId, generated, skipped = |existing|, rangeDays }
```

| Decision | Reason |
|---|---|
| Idempotent (skip existing dates + unique constraint) | Extending a schedule window is a normal operation; re-running never duplicates rows |
| All-or-nothing transaction | One bad `arrivalDayOffset` produces one clear error, not a partial batch |
| Airports resolved once | Avoids one Feign call per date |
| 400-day cap | Bounds rows created per request |
| `saveAll` in one transaction | `hibernate.jdbc.batch_size: 50` and `order_inserts` are configured, but with `IDENTITY` keys Hibernate does not batch inserts at JDBC level; the benefit is a single transaction |

---

## 12. API contract

Base URL through the gateway: `http://localhost:8080`. All routes below are forwarded by the gateway's `flight-service` route (`/api/flight/**`, `/api/schedule/**`, `/api/flight-instance/**` -> `lb://flight-ops-service`).

### 12.1 Flights

| Method | Path | Role | Notes |
|---|---|---|---|
| `POST` | `/api/flight` | `AIRLINE_OWNER` | `201`; body below |
| `GET` | `/api/flight/airline` | `AIRLINE_OWNER` | Caller's active flights |
| `GET` | `/api/flight/{id}` | authenticated | Flight row (no nested summaries) |
| `PUT` | `/api/flight/{id}` | `AIRLINE_OWNER` | `{ "defaultAircraftId": 6 }`; aircraft ownership re-checked |
| `POST` | `/api/flight/status/{id}` | `AIRLINE_OWNER`, `SYSTEM_ADMIN` | `{ "status": "ACTIVE" \| "INACTIVE" }` |
| `DELETE` | `/api/flight/{id}` | `AIRLINE_OWNER` | `204`; soft delete (`active=false`, `INACTIVE`); `409 FLIGHT_HAS_SCHEDULES` if any schedule exists |

```json
POST /api/flight
{ "flightNumber": "6E-2341", "originAirportId": 1, "destinationAirportId": 2, "defaultAircraftId": 5 }
```

Validation: `flightNumber` `@NotNull @Size(2..10)`, other fields `@NotNull`. `airlineId` is resolved from the token. The create response includes `airline` (id, name, code, logoUrl) and `origin`/`destination` (id, iataCode, name, city, timezone) summaries from the Feign responses; these summaries are not persisted.

### 12.2 Schedules

| Method | Path | Role | Notes |
|---|---|---|---|
| `POST` | `/api/schedule` | `AIRLINE_OWNER` | `201`; flight must be owned and `ACTIVE` |
| `GET` | `/api/schedule/airline` | `AIRLINE_OWNER` | Caller's `ACTIVE` schedules |
| `GET` | `/api/schedule/{id}` | authenticated | |
| `PUT` | `/api/schedule/{id}` | `AIRLINE_OWNER` | Same body minus `flightId`; `409 SCHEDULE_HAS_INSTANCES` once instances exist |
| `DELETE` | `/api/schedule/{id}` | `AIRLINE_OWNER` | `204`; sets `INACTIVE`; `409 SCHEDULE_HAS_INSTANCES` once instances exist |

```json
POST /api/schedule
{
  "flightId": 10,
  "aircraftId": 5,
  "departureTime": "06:00:00",
  "arrivalTime": "08:15:00",
  "arrivalDayOffset": 0,
  "operatingDays": ["MONDAY", "WEDNESDAY", "FRIDAY", "SUNDAY"],
  "validFrom": "2026-10-01",
  "validTo": "2027-03-31"
}
```

| Field | Rules |
|---|---|
| `flightId` | `@NotNull`; owned, active flight |
| `aircraftId` | Optional; defaults to the flight's default aircraft; must belong to caller's airline |
| `departureTime`, `arrivalTime` | `@NotNull` |
| `arrivalDayOffset` | `@Min(-1) @Max(3)` |
| `operatingDays` | `@NotEmpty` |
| `validFrom`, `validTo` | `@NotNull`; `validTo` before `validFrom` -> `400 VALID_TO_MUST_BE_AFTER_VALID_FROM` |

Timing (positive duration) is validated at generation time, when airport timezones are resolved.

### 12.3 Flight instances

| Method | Path | Role | Notes |
|---|---|---|---|
| `POST` | `/api/flight-instance` | `AIRLINE_OWNER` | Generate; `201` |
| `POST` | `/api/flight-instance/search` | authenticated | Paged search |
| `GET` | `/api/flight-instance/{id}` | authenticated | Detail |
| `GET` | `/api/flight-instance/bulk?ids=1,2,3` | authenticated | Up to 100 ids (`400 BULK_LIMIT_EXCEEDED` otherwise) |
| `POST` | `/api/flight-instance/status/{id}` | `AIRLINE_OWNER`, `SYSTEM_ADMIN` | `{ "status": "BOARDING" }`; transition map enforced |
| `PUT` | `/api/flight-instance/{id}` | `AIRLINE_OWNER` | Same body and behaviour as the status endpoint |
| `DELETE` | `/api/flight-instance/{id}` | `AIRLINE_OWNER` | `204`; only `SCHEDULED` and future |

```json
POST /api/flight-instance
{ "scheduleId": 3, "fromDate": "2026-10-01", "toDate": "2026-12-31" }

201
{ "scheduleId": 3, "generated": 52, "skipped": 0, "rangeDays": 92 }
```

**Search request** (all filters optional):

```json
{ "originAirportId": 1, "destinationAirportId": 2, "date": "2026-10-05",
  "airlineId": 1, "status": null, "cabinClass": "ECONOMY", "page": 0, "size": 20 }
```

- `date` matches `flightDate` (origin-local).
- Without `status`, `CANCELLED` instances are excluded; with `status`, only that status is returned.
- `cabinClass` is accepted but not used as a filter (seat and fare data live in other services).
- `size` is clamped to `1..100`, `page` to `>= 0`; results are sorted by `departureUtc` ascending.

**Response** (`PageResponse` with `content`, `page`, `size`, `totalElements`, `totalPages`, `last`); each item:

```json
{
  "id": 101,
  "scheduleId": 3,
  "flightNumber": "6E-2341",
  "flightDate": "2026-10-05",
  "airlineId": 1,
  "aircraftId": 5,
  "originAirportId": 1,
  "destinationAirportId": 2,
  "airline": null,
  "origin": { "id": 1, "timezone": "Asia/Kolkata" },
  "destination": { "id": 2, "timezone": "Asia/Kolkata" },
  "departureUtc": "2026-10-05T00:30:00Z",
  "departureLocal": "2026-10-05T06:00+05:30[Asia/Kolkata]",
  "arrivalUtc": "2026-10-05T02:45:00Z",
  "arrivalLocal": "2026-10-05T08:15+05:30[Asia/Kolkata]",
  "durationMinutes": 135,
  "status": "SCHEDULED"
}
```

Both UTC and local times are returned: clients display local, while services doing date math use UTC. Airline names and airport codes are not embedded; clients resolve them from Airline/Location Service by id.

---

## 13. API consumed by other services

Pricing, Seat and Booking each declare `@FeignClient(name = "flight-ops-service")` calling `GET /api/flight-instance/{id}`, and read a subset of the response:

| Consumer | Fields read |
|---|---|
| Pricing | `id`, `flightNumber`, `airlineId`, `aircraftId`, `departureUtc`, `status` |
| Seat | `id`, `flightNumber`, `airlineId`, `aircraftId`, `departureUtc`, `status` |
| Booking | `id`, `flightNumber`, `airlineId`, `departureUtc`, `status` |

`GET /api/flight-instance/bulk?ids=` returns the same shape for up to 100 instances.

---

## 14. Error handling

`GlobalExceptionHandler` returns `ApiError { timestamp, status, error, code, message, path, fieldErrors }`. Most exceptions carry their code as the message.

| Source | Status | Code |
|---|---|---|
| `MethodArgumentNotValidException` | 400 | `VALIDATION_FAILED` (+ `fieldErrors`) |
| `IllegalArgumentException` | 400 | `INVALID_ROUTE`, `VALID_TO_MUST_BE_AFTER_VALID_FROM`, `INVALID_GENERATION_RANGE`, `GENERATION_RANGE_TOO_LARGE`, `RANGE_OUTSIDE_SCHEDULE_VALIDITY`, `BULK_LIMIT_EXCEEDED` |
| `AccessDeniedException` | 403 | `ACCESS_DENIED`; message `AIRCRAFT_NOT_OWNED`, `NOT_YOUR_SCHEDULE`, `NOT_YOUR_INSTANCE`, or the `@PreAuthorize` denial |
| `ResourceNotFoundException` | 404 | `FLIGHT_NOT_FOUND`, `SCHEDULE_NOT_FOUND`, `INSTANCE_NOT_FOUND`, `AIRLINE_NOT_FOUND`, `ORIGIN_AIRPORT_NOT_FOUND`, `DESTINATION_AIRPORT_NOT_FOUND`, `AIRPORT_NOT_FOUND` |
| `DuplicateResourceException` | 409 | `FLIGHT_NUMBER_EXISTS` |
| `IllegalStateException` | 409 | `AIRLINE_NOT_APPROVED`, `AIRPORT_NOT_ACTIVE`, `FLIGHT_NOT_ACTIVE`, `FLIGHT_HAS_SCHEDULES`, `SCHEDULE_HAS_INSTANCES`, `INSTANCE_DELETE_BLOCKED` |
| `InvalidScheduleException` | 409 | `INVALID_SCHEDULE_TIMING` |
| `InvalidStateTransitionException` | 409 | `INVALID_STATUS_TRANSITION` |
| `DataIntegrityViolationException` | 409 | `CONSTRAINT_VIOLATION` (e.g. concurrent insert hitting a unique key) |
| `RemoteServiceException` | 503 | `AIRLINE_SERVICE_UNAVAILABLE`, `LOCATION_SERVICE_UNAVAILABLE` |

Ownership failures on flights and schedules return 404 (the lookup is scoped by airline id), so callers cannot probe for other airlines' ids. Generation and instance writes on another airline's data return 403.

---

## 15. Configuration and deployment

| Setting | Value |
|---|---|
| `spring.application.name` | `flight-ops-service` (Eureka id used by the gateway and Feign clients) |
| Datasource | `jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_flightops_db}?createDatabaseIfNotExist=true&...&serverTimezone=UTC` |
| JPA | `ddl-auto: update`, `open-in-view: false`, `jdbc.batch_size: 50`, `order_inserts: true` |
| Feign | default `connectTimeout` 3000 / `readTimeout` 5000; `airline-service` and `location-service` 3000 / 3000 |
| Eureka | `defaultZone: ${EUREKA_URL:http://localhost:8761/eureka}`, `prefer-ip-address: true` locally |
| Actuator | `health`, `info` exposed and unauthenticated |

**Docker Compose.** The `flight-service` container is built from the shared root `Dockerfile` (`MODULE: flight-service`), uses the shared `mysql` container (its own schema `airlinq_flightops_db`), and starts after `mysql` and `eureka-server` are healthy. Compose sets `EUREKA_INSTANCE_PREFERIPADDRESS=false` and `EUREKA_INSTANCE_HOSTNAME=flight-service`, so the instance registers with its resolvable container name. The healthcheck polls `/actuator/health` on port 5005. Among the application services, only the gateway (8080) and Eureka (8761) publish ports to the host.
