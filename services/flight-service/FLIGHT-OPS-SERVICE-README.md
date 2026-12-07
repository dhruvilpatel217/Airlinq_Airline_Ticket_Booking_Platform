# AirLinq — Flight Ops Service (Flights, Schedules & Flight Instances)

> Port: **5005** · Database: **airlinq_flightops_db** · Registers with: **Eureka (8761)** · Exposed publicly only through: **API Gateway (8080)**
>
> Build this **after** User, Location, and Airline Service. **Before** Pricing and Seat.

This is the biggest step up so far. Every previous service consumed at most one dependency; this one consumes **two** (Airline + Location), and has to decide what to do when one succeeds and the other doesn't. It's also the first service with a real **fan-out model** — one `FlightSchedule` a human creates becomes hundreds of dated `FlightInstance` rows a machine generates — and the first place where the airport timezones you stored two services ago finally have to be used correctly, or every international duration in the system is wrong.

Everything downstream depends on what you build here. Pricing prices a flight instance. Seat generates seats for a flight instance. Booking books against a flight instance. If the model here is wrong, it's wrong in four more services.

---

## Table of Contents

1. [Scope — what this service owns](#1-scope--what-this-service-owns)
2. [What's new compared to the previous three services](#2-whats-new-compared-to-the-previous-three-services)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [The Flight → Schedule → Instance model (read this first)](#4-the-flight--schedule--instance-model-read-this-first)
5. [Timezones — the part everyone gets wrong once](#5-timezones--the-part-everyone-gets-wrong-once)
6. [Authorization model](#6-authorization-model)
7. [Flight instance status lifecycle](#7-flight-instance-status-lifecycle)
8. [Domain model](#8-domain-model)
9. [Low Level Design (LLD)](#9-low-level-design-lld)
10. [Database design](#10-database-design)
11. [Feign — consuming two services](#11-feign--consuming-two-services)
12. [Schedule → instance generation algorithm](#12-schedule--instance-generation-algorithm)
13. [API contract](#13-api-contract)
14. [The Feign contract you are publishing](#14-the-feign-contract-you-are-publishing)
15. [Error handling](#15-error-handling)
16. [Configuration & Docker](#16-configuration--docker)
17. [Implementation order (build checklist)](#17-implementation-order-build-checklist)
18. [Testing plan](#18-testing-plan)
19. [Common mistakes to avoid](#19-common-mistakes-to-avoid)
20. [What "done" looks like](#20-what-done-looks-like)

---

## 1. Scope — what this service owns

**In scope**

| Capability | Actor | Notes |
|---|---|---|
| Flight (route) creation | Airline owner | A route: airline + origin + destination + aircraft type, no dates |
| Flight schedule creation | Airline owner | Recurring pattern: days of week, departure/arrival local time, validity window |
| Flight instance generation | Airline owner (or system) | Expands a schedule into dated, bookable instances |
| Flight instance search | Any authenticated user | The actual "search flights" the whole platform exists for |
| Flight status lifecycle | Airline owner / admin | `SCHEDULED → BOARDING → DEPARTED → ARRIVED`, plus `CANCELLED`/`DELAYED` |
| Flight ownership scoping | Airline owner | Same IDOR discipline as Airline Service |

**Out of scope**

- Fares — Pricing Service reads a `flightInstanceId` and attaches prices.
- Seats — Seat Service reads a `flightInstanceId` and generates seat instances from the aircraft's cabin capacities (fetched from Airline Service).
- Baggage policy — Pricing Service.
- Booking — Booking Service, which is this service's biggest consumer.

**Consumers**

| Consumer | Why it calls |
|---|---|
| Pricing (5006) | Resolve a flight instance to attach/search fares against |
| Seat (5007) | Resolve a flight instance + its aircraft to generate seat instances |
| Booking (5003) | Confirm the flight instance exists, is bookable, has capacity left in the requested cabin |
| Client | The search screen — this is the endpoint the whole product is built around |

---

## 2. What's new compared to the previous three services

| Concept | First appears here | Why it matters |
|---|---|---|
| **Two Feign consumers in one service** | `AirlineClient` + `LocationClient` | Two independent failure points per request |
| **Generator pattern** | One schedule → N instances | Different concern from CRUD: idempotency, bulk insert, date math |
| **Timezone-correct scheduling** | Local departure/arrival times | Gets your duration and your UTC instant right or wrong for every route |
| **Rich, multi-filter search** | `POST /api/flight-instance/search` | The service's actual product surface |
| **Two-level Feign validation** | Airline must be `APPROVED` *and* aircraft must belong to it *and* both airports must be `active` | Three remote facts, one local decision |
| **A denormalised read model** | Flight instance carries airline/aircraft/airport summaries | Search results must render without N further calls |

---

## 3. High Level Design (HLD)

### 3.1 Position in the platform

```
                          Client (search)
                                |
                                v
                        API Gateway :8080
                                |
                +---------------+----------------+
                |               |                |
                v               v                v
        Airline Service   Flight Ops Service   Location Service
           :5002    <---------  :5005  --------->   :5004
              ^          Feign     |     Feign          ^
              |                    v                    |
              |            MySQL: flightops_db           |
              |                    ^                     |
              |                    | Feign                |
              |         +----------+----------+          |
              |         |          |          |          |
              |      Pricing     Seat      Booking        |
              |       :5006     :5007      :5003          |
              +----------------------------------+--------+
                    (Booking eventually calls all three)
```

Flight Ops sits at the centre of the read graph. Almost everything from here downstream traces back to a `flightInstanceId`.

### 3.2 Create-flight-schedule flow — the two-provider validation

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant G as API Gateway
    participant F as Flight Ops
    participant AL as Airline Service
    participant LO as Location Service
    participant DB as MySQL

    O->>G: POST /api/schedule (Bearer owner token)
    G->>F: forward + X-User-Id: 7
    F->>F: @Valid on CreateScheduleRequest
    F->>AL: GET /api/airline/admin  (owner's own airline)
    alt airline not APPROVED
        AL-->>F: {status: "PENDING"}
        F-->>O: 409 AIRLINE_NOT_APPROVED
    else
        AL-->>F: {id:1, status:"APPROVED"}
        F->>AL: GET /api/aircraft/{aircraftId}
        alt aircraft.airline.id != 1
            F-->>O: 403 AIRCRAFT_NOT_OWNED
        else
            F->>LO: GET /api/airport/{originId}
            F->>LO: GET /api/airport/{destinationId}
            alt either inactive, or origin == destination
                F-->>O: 409 INVALID_ROUTE
            else
                F->>DB: INSERT flight, flight_schedule
                F-->>O: 201 FlightScheduleResponse
            end
        end
    end
```

Four remote checks before one local write. This is normal for the service and exactly why timeouts and clean error decoding (built in Airline Service) matter even more here — one hung dependency now blocks a chain of four calls instead of one.

### 3.3 Generate-instances flow — the fan-out

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant F as Flight Ops
    participant DB as MySQL

    O->>F: POST /api/flight-instance {scheduleId, fromDate, toDate}
    F->>DB: findById(scheduleId), ownership check
    F->>F: for each date in [fromDate, toDate]:<br/> if date.dayOfWeek in schedule.operatingDays:<br/>   compute departureUtc, arrivalUtc
    F->>DB: findExisting(scheduleId, dates) -- idempotency check
    F->>DB: batch INSERT new instances only (status = SCHEDULED)
    F-->>O: 201 { generated: 42, skipped: 3 (already existed) }
```

### 3.4 Search flow — the read path everything else is built to support

```mermaid
sequenceDiagram
    participant C as Client
    participant F as Flight Ops
    participant DB as MySQL

    C->>F: POST /api/flight-instance/search<br/>{origin, destination, date, cabinClass?}
    F->>DB: query with joins on flight, denormalized airport/airline fields
    DB-->>F: matching instances
    F-->>C: [ {id, flightNumber, airline{...}, origin{...}, destination{...},<br/> departureUtc, arrivalUtc, durationMinutes, status} ]
```

No Feign calls on the search path. That's deliberate and covered in section 8 — search must never be N remote calls deep.

---

## 4. The Flight → Schedule → Instance model (read this first)

This is the conceptual core of the whole service. Get the three-level model straight before writing any entity.

```
Flight                    "IndiGo flies BOM → DEL using an A320"
  (the route; no dates, no times)
     |
     | one flight has many schedules (e.g. a weekday schedule
     | and a separate weekend schedule with different timings)
     v
FlightSchedule             "This route departs 06:00 local, arrives 08:15 local,
  (a recurring pattern)     on Mon/Wed/Fri/Sun, from 1 Oct to 31 Mar"
     |
     | one schedule generates many instances, one per operating date
     | in the validity window
     v
FlightInstance              "6E-2341 on 2026-10-06, departs 06:00 IST / 00:30 UTC,
  (one specific, bookable   arrives 08:15 IST / 02:45 UTC, status SCHEDULED"
   flight on one date)
```

**Why three levels and not two?**

The naive design is "a flight has a date". That works until an airline owner wants to change the Tuesday departure time without touching every other day, or wants to run the route on weekdays year-round but only on weekends for the winter season, or wants to cancel just the flights in a strike week without deleting the route. Real airlines schedule this way — a route can have multiple overlapping patterns — and the three-level model is what lets each of those be a small, local change instead of touching thousands of rows.

**Why not two levels the other way (Flight + Instance, no Schedule)?**

Then generating "every Monday for the next six months" means the client submits 26 near-identical create requests, or you invent bulk-create logic that duplicates what a `FlightSchedule` already models cleanly. The schedule *is* the bulk-create logic, expressed as data instead of as a loop in a controller.

**What "generation" actually means operationally.** `FlightSchedule` is a template; it produces nothing bookable by itself. `POST /api/flight-instance` (generate) reads the template, walks the date range, and materialises one `FlightInstance` row per operating date. This is a deliberate, explicit, idempotent action — not something that happens automatically on schedule creation. Section 12 covers the algorithm; the design reason is that an owner may want to review or adjust the schedule before committing months of instances, and because generation is the operation most likely to need re-running (extending the window, regenerating after a schedule edit), it earns its own endpoint and its own idempotency guarantee.

---

## 5. Timezones — the part everyone gets wrong once

You stored `timezone` as an IANA zone id on every airport in Location Service specifically for this moment.

**The problem.** An airline owner enters a schedule in local time, because that's how humans think about flights: "departs 06:00, arrives 08:15." But 06:00 at `BOM` (`Asia/Kolkata`, UTC+5:30) and 06:00 at `JFK` (`America/New_York`, UTC-5, or UTC-4 in DST) are different instants, and the "arrives 08:15" is 08:15 **at the destination's zone**, not the origin's. If you store both as naive `LocalTime` values and subtract them, you get nonsense the moment the two airports aren't in the same zone — and even a same-zone flight breaks twice a year if you use a fixed offset instead of an IANA id, because India doesn't observe DST but most of the world does.

**The model, precisely.**

| Field on `FlightInstance` | Type | Meaning |
|---|---|---|
| `flightDate` | LocalDate | The date the schedule says this instance runs, in the **origin's** local calendar |
| `departureLocalTime` | LocalTime | Copied from the schedule, origin's local clock |
| `arrivalLocalTime` | LocalTime | Copied from the schedule, destination's local clock |
| `departureUtc` | Instant | **Computed.** The single source of truth for "when does this actually leave" |
| `arrivalUtc` | Instant | **Computed.** |
| `durationMinutes` | Integer | **Computed** as `Duration.between(departureUtc, arrivalUtc).toMinutes()` |

**Computation, at generation time:**

```java
ZoneId originZone = ZoneId.of(originAirport.getTimezone());       // "Asia/Kolkata"
ZoneId destZone   = ZoneId.of(destinationAirport.getTimezone());  // "America/New_York"

ZonedDateTime departureZoned =
        ZonedDateTime.of(flightDate, schedule.getDepartureTime(), originZone);
Instant departureUtc = departureZoned.toInstant();

// arrival date is NOT necessarily the same as flightDate — a flight can land
// the next calendar day, either from genuine duration or from crossing the
// International Date Line. schedule stores an explicit dayOffset for this.
LocalDate arrivalDate = flightDate.plusDays(schedule.getArrivalDayOffset());
ZonedDateTime arrivalZoned =
        ZonedDateTime.of(arrivalDate, schedule.getArrivalTime(), destZone);
Instant arrivalUtc = arrivalZoned.toInstant();

int durationMinutes = (int) Duration.between(departureUtc, arrivalUtc).toMinutes();

if (durationMinutes <= 0) {
    throw new InvalidScheduleException("Computed non-positive flight duration — check arrivalDayOffset");
}
```

**`arrivalDayOffset` is the field almost everyone forgets.** A 14-hour BOM→JFK flight departing 02:00 IST lands around 07:00 EDT the *same* day by the clock, despite 14 real hours passing — the timezones absorb most of the apparent gap. A short regional hop crossing the date line can land the *next* calendar day despite lasting two hours. There is no way to infer this from two `LocalTime` values; it has to be explicit input on the schedule, and your validation (`durationMinutes <= 0` after computing) is the safety net that catches an owner who got it wrong.

**Store `Instant`, display `ZonedDateTime`.** Persist `departureUtc`/`arrivalUtc` as UTC (`TIMESTAMP` in MySQL, `Instant` in Java — never `LocalDateTime`, which silently drops zone information). Convert to the relevant local zone only in the API response, for display. Every comparison, sort, and "is this flight in the future" check in the backend operates on the UTC instant. This exact discipline is what Booking Service will rely on to correctly expire a pending booking or reject a booking on a departed flight.

**Search by date is therefore a range query, not an equality check.** "Flights from BOM on 6 Oct" means `departureUtc` between the start and end of 6 October **in BOM's local zone**, converted to UTC — not `flightDate = '2026-10-06'` as a naive string match, because `flightDate` is stored in the origin's calendar but a client searching by destination-local date would get the wrong day. For this project, search by origin-local date (the way every airline site works) and be consistent.

---

## 6. Authorization model

Same header-forwarding mechanism as every prior service.

| Endpoint | Gateway role | Additional service-level rule |
|---|---|---|
| `POST /api/flight` | `AIRLINE_OWNER` | Airline must be `APPROVED`; aircraft must belong to it |
| `GET /api/flight/airline` | `AIRLINE_OWNER` | Own flights only, from token |
| `PUT` / `DELETE /api/flight/{id}` | `AIRLINE_OWNER` | Own flight only |
| `POST /api/flight/status/{id}` | `AIRLINE_OWNER` / `SYSTEM_ADMIN` | Legal transitions only |
| `POST /api/schedule` | `AIRLINE_OWNER` | Underlying flight must be owned |
| `GET /api/schedule/airline` | `AIRLINE_OWNER` | Own schedules |
| `PUT` / `DELETE /api/schedule/{id}` | `AIRLINE_OWNER` | Own schedule; delete blocked once instances exist |
| `POST /api/flight-instance` (generate) | `AIRLINE_OWNER` | Own schedule |
| `POST /api/flight-instance/search` | any authenticated | Read-only, no ownership filter — this is the public product |
| `GET /api/flight-instance/{id}` | any authenticated | Public detail view |
| `PUT` / `DELETE /api/flight-instance/{id}` | `AIRLINE_OWNER` | Own instance; blocked once bookings exist (see §7) |

The ownership pattern from Airline Service repeats exactly: derive the owner's airline id from the token, never accept it in the body, and check every path-parameterised resource against it with one shared helper — here it's `loadOwnedFlight(id)` / `loadOwnedSchedule(id)` rather than a single aircraft helper, because ownership now has to walk `FlightInstance → FlightSchedule → Flight → Airline.ownerId`.

---

## 7. Flight instance status lifecycle

```
              generate
                 |
                 v
             SCHEDULED
             /    |    \
            /     |     \
     delay /  board|      \ cancel
          v        v        \
       DELAYED  BOARDING     v
          |        |     CANCELLED
          | board   | depart
          v         v
       BOARDING  DEPARTED
                     |
                     | arrive
                     v
                  ARRIVED
```

| From | Allowed to |
|---|---|
| `SCHEDULED` | `BOARDING`, `DELAYED`, `CANCELLED` |
| `DELAYED` | `BOARDING`, `CANCELLED` |
| `BOARDING` | `DEPARTED`, `CANCELLED` |
| `DEPARTED` | `ARRIVED` |
| `ARRIVED` | — terminal |
| `CANCELLED` | — terminal |

Same enum-with-transition-map pattern as `AirlineStatus`. Reuse the idea, not the code — the states are different.

**The status that actually matters to the rest of the platform is `CANCELLED`.** When a flight instance is cancelled:

- Booking Service must be able to find every booking against it and trigger cancellation/refund. This service doesn't own bookings, so it can't do that directly — it can only guarantee the flight instance itself correctly reports `CANCELLED` so Booking Service (which should poll or, later, subscribe to an event) can react. Document this handoff clearly; it's the same cross-service-consistency gap you've seen at every layer.
- `Seat` and `Pricing` searches must exclude cancelled instances by default.

**Delete vs cancel.** `DELETE /api/flight-instance/{id}` should only be allowed while status is `SCHEDULED` **and** no bookings exist against it (ask Booking Service, or — simpler for now — just disallow delete once the instance is in the past or once any downstream service has touched it; track a `hasBookings` boolean this service doesn't itself have visibility into). For anything already exposed to the public search, cancel, don't delete. A hard delete removes the row a booking references.

---

## 8. Domain model

### 8.1 Flight (the route)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `airlineId` | Long | From Airline Service, no local FK |
| `flightNumber` | String(10) | e.g. `6E-2341`. Unique per airline, not globally |
| `originAirportId` | Long | From Location Service |
| `destinationAirportId` | Long | From Location Service |
| `defaultAircraftId` | Long | From Airline Service — the "usual" aircraft; a schedule can override |
| `status` | FlightStatus | `ACTIVE` / `INACTIVE` — whether new schedules can be created against it |
| `active` | boolean | Soft delete |
| `createdAt` / `updatedAt` | LocalDateTime | |

`UNIQUE(airline_id, flight_number)` — IndiGo's `6E-2341` and a different airline's `6E-2341` never collide because your platform issues codes per airline, not globally, mirroring how real flight numbers work.

### 8.2 FlightSchedule (the recurring pattern)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `flight` | Flight `@ManyToOne(LAZY)` | |
| `aircraftId` | Long | Overrides `flight.defaultAircraftId` if set |
| `departureTime` | LocalTime | Origin-local |
| `arrivalTime` | LocalTime | Destination-local |
| `arrivalDayOffset` | int | 0, 1, or rarely -1 (date-line crossing westbound) |
| `operatingDays` | Set\<DayOfWeek\> | Stored as a bitmask or a join table — see below |
| `validFrom` | LocalDate | Schedule effective from |
| `validTo` | LocalDate | Schedule effective until |
| `status` | ScheduleStatus | `ACTIVE` / `INACTIVE` |
| `createdAt` / `updatedAt` | LocalDateTime | |

**`operatingDays` representation.** Two reasonable options: a join table (`schedule_operating_days(schedule_id, day_of_week)`) or a single `TINYINT` bitmask (bit 0 = Monday … bit 6 = Sunday). The join table is more conventionally JPA (`@ElementCollection`) and easier to query with plain SQL; the bitmask is one column and trivial to check in Java (`(mask >> dayOfWeek.getValue()-1 & 1) == 1`). Either is fine for this project — pick the join table if you want the `@ElementCollection` practice, the bitmask if you'd rather keep the schema flat. This doc assumes the join table below.

### 8.3 FlightInstance (the bookable unit)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `schedule` | FlightSchedule `@ManyToOne(LAZY)` | |
| `flightNumber` | String(10) | Denormalised from `flight` — avoids a join on every search |
| `flightDate` | LocalDate | Origin-local calendar date |
| `originAirportId`, `destinationAirportId` | Long | Denormalised from `flight` |
| `airlineId`, `aircraftId` | Long | Denormalised — search must not join across three tables per row |
| `departureUtc`, `arrivalUtc` | Instant | Computed, see §5 |
| `durationMinutes` | Integer | Computed |
| `status` | FlightInstanceStatus | See §7 |
| `createdAt` / `updatedAt` | LocalDateTime | |

`UNIQUE(schedule_id, flight_date)` — the idempotency guarantee for generation. Running "generate" twice over an overlapping date range must not create duplicate instances; the unique constraint makes that a database-enforced fact, not just an application convention.

### 8.4 Why so much denormalisation on `FlightInstance`

This is the one deliberate departure from "normalise, then optimise if needed" in the whole project, and it's worth defending explicitly rather than leaving it looking like an oversight.

`FlightInstance` is read enormously more than it's written — every search hits it, every booking hits it, every price lookup hits it — and it is written exactly once (generation) and rarely updated (status changes). A search result needs airline name, aircraft model, both airport codes and cities, all without a Feign call per row. Two ways to get there: join across three local tables *and* enrich with two remote calls per result, or denormalise the ids you'll filter on on write and carry the *display* fields client-side or via a single batched enrichment call.

The approach here: store the **ids** (`airlineId`, `aircraftId`, `originAirportId`, `destinationAirportId`) denormalised onto the instance so search/filter stays a single local query, and build the response by resolving names/logos with one **bulk** Feign call per unique id-set in the result page (`GET /api/airline/bulk?ids=1,3,7`), not one call per row. That keeps the hot path — filtering and sorting hundreds of instances — entirely local, and bounds the remote-call cost to "a handful of bulk calls per search" regardless of result size.

If you didn't build a `/bulk` endpoint on Airline/Location Service yet, this is the point where it stops being optional — go add it before writing the search response assembler.

---

## 9. Low Level Design (LLD)

### 9.1 Package structure

```
flight-ops-service/
├── Dockerfile
├── pom.xml
└── src/main/java/com/airlinq/flightopsservice/
    ├── FlightOpsServiceApplication.java      // @EnableFeignClients
    │
    ├── config/
    │   ├── SecurityConfig.java               // shared
    │   ├── HeaderAuthenticationFilter.java   // shared
    │   ├── FeignConfig.java
    │   └── FeignRequestInterceptor.java      // shared
    │
    ├── client/
    │   ├── AirlineClient.java
    │   ├── LocationClient.java
    │   ├── dto/
    │   │   ├── AirlineResponse.java          // local copies, ignoreUnknown
    │   │   ├── AircraftResponse.java
    │   │   └── AirportResponse.java
    │   └── FeignErrorDecoder.java
    │
    ├── controller/
    │   ├── FlightController.java             // /api/flight/**
    │   ├── ScheduleController.java           // /api/schedule/**
    │   └── FlightInstanceController.java     // /api/flight-instance/**
    │
    ├── service/
    │   ├── FlightService.java
    │   ├── ScheduleService.java
    │   ├── FlightInstanceService.java
    │   ├── InstanceGenerationService.java    // the fan-out algorithm, isolated
    │   └── impl/ ...
    │
    ├── repository/
    │   ├── FlightRepository.java
    │   ├── FlightScheduleRepository.java
    │   ├── FlightInstanceRepository.java
    │   └── specification/
    │       └── FlightInstanceSpecification.java  // the search filters
    │
    ├── entity/
    │   ├── Flight.java
    │   ├── FlightSchedule.java
    │   └── FlightInstance.java
    │
    ├── enums/
    │   ├── FlightStatus.java
    │   ├── ScheduleStatus.java
    │   └── FlightInstanceStatus.java         // with canTransitionTo()
    │
    ├── dto/request/ ... response/ ...
    ├── mapper/
    ├── util/CurrentUser.java
    └── exception/
        ├── InvalidRouteException.java        // NEW
        ├── InvalidScheduleException.java     // NEW
        └── GlobalExceptionHandler.java
```

### 9.2 Repositories — the interesting ones

```java
public interface FlightRepository extends JpaRepository<Flight, Long> {
    List<Flight> findByAirlineId(Long airlineId);
    Optional<Flight> findByIdAndAirlineId(Long id, Long airlineId);
    boolean existsByAirlineIdAndFlightNumber(Long airlineId, String flightNumber);
}

public interface FlightScheduleRepository extends JpaRepository<FlightSchedule, Long> {
    Optional<FlightSchedule> findByIdAndFlight_Airline_OwnerId(Long id, Long ownerId);
    // note: Airline is NOT a local entity here — this is why ownership is checked
    // in the service against the Feign-resolved airline, not via a JPA path like this
}

public interface FlightInstanceRepository
        extends JpaRepository<FlightInstance, Long>, JpaSpecificationExecutor<FlightInstance> {

    boolean existsByScheduleIdAndFlightDate(Long scheduleId, LocalDate date);
    List<FlightInstance> findByScheduleIdAndFlightDateIn(Long scheduleId, List<LocalDate> dates);
    List<FlightInstance> findByScheduleId(Long scheduleId);
}
```

**The commented line matters.** Unlike Location Service's `Airport → City`, here `Flight` does **not** have a local `Airline` entity to walk via JPA — `airlineId` is a plain `Long` pointing at a different database. So "does this owner own this flight" cannot be a derived query path; it has to be: load the flight, take its `airlineId`, compare to the airline resolved from the owner's token (via Feign or, more efficiently, compare against the `airlineId` you already resolved once per request and cached in the `CurrentUser`-adjacent context). Write this as a service-layer check, not a repository method — the repository has no way to express it.

### 9.3 `InstanceGenerationService` — kept separate on purpose

The fan-out algorithm (§12) is different in shape from everything else in the service: it's a loop over dates, not a single entity mutation, and it needs to be transactional as one unit and safely re-runnable. Isolating it in its own service class (rather than folding it into `ScheduleServiceImpl`) keeps `ScheduleServiceImpl` a normal CRUD service and keeps the one genuinely algorithmic piece of this whole service testable on its own, with no Spring context and no database — pure function from `(schedule, dateRange, existingDates)` to `List<FlightInstance>`.

### 9.4 Transaction boundaries

Same rule as Airline Service, stated once more because it bites hardest here: **resolve everything from Feign before opening the transactional write.** Creating a flight makes up to four remote calls (owner's airline, aircraft, origin airport, destination airport); do all four first, collect the results, *then* enter the `@Transactional` method that only touches the local database. Generation makes zero Feign calls — it only reads the already-persisted schedule — so it can be `@Transactional` around the whole batch insert without this concern.

---

## 10. Database design

```sql
CREATE TABLE flights (
    id                  BIGINT      NOT NULL AUTO_INCREMENT,
    airline_id          BIGINT      NOT NULL,
    flight_number       VARCHAR(10) NOT NULL,
    origin_airport_id   BIGINT      NOT NULL,
    destination_airport_id BIGINT   NOT NULL,
    default_aircraft_id BIGINT      NOT NULL,
    status              VARCHAR(20) NOT NULL,
    active              BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at          DATETIME    NOT NULL,
    updated_at          DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_flight_airline_number (airline_id, flight_number),
    KEY idx_flights_airline (airline_id),
    KEY idx_flights_route (origin_airport_id, destination_airport_id)
);

CREATE TABLE flight_schedules (
    id                  BIGINT      NOT NULL AUTO_INCREMENT,
    flight_id           BIGINT      NOT NULL,
    aircraft_id         BIGINT,
    departure_time      TIME        NOT NULL,
    arrival_time        TIME        NOT NULL,
    arrival_day_offset  TINYINT     NOT NULL DEFAULT 0,
    valid_from          DATE        NOT NULL,
    valid_to            DATE        NOT NULL,
    status              VARCHAR(20) NOT NULL,
    created_at          DATETIME    NOT NULL,
    updated_at          DATETIME,
    PRIMARY KEY (id),
    KEY idx_schedules_flight (flight_id),
    CONSTRAINT fk_schedule_flight FOREIGN KEY (flight_id) REFERENCES flights (id)
);

CREATE TABLE schedule_operating_days (
    schedule_id BIGINT      NOT NULL,
    day_of_week VARCHAR(10) NOT NULL,   -- MONDAY .. SUNDAY
    PRIMARY KEY (schedule_id, day_of_week),
    CONSTRAINT fk_sod_schedule FOREIGN KEY (schedule_id)
        REFERENCES flight_schedules (id) ON DELETE CASCADE
);

CREATE TABLE flight_instances (
    id                      BIGINT      NOT NULL AUTO_INCREMENT,
    schedule_id             BIGINT      NOT NULL,
    flight_number           VARCHAR(10) NOT NULL,
    flight_date             DATE        NOT NULL,
    origin_airport_id       BIGINT      NOT NULL,
    destination_airport_id  BIGINT      NOT NULL,
    airline_id              BIGINT      NOT NULL,
    aircraft_id              BIGINT     NOT NULL,
    departure_utc            TIMESTAMP  NOT NULL,
    arrival_utc               TIMESTAMP NOT NULL,
    duration_minutes          INT       NOT NULL,
    status                   VARCHAR(20) NOT NULL,
    created_at               DATETIME  NOT NULL,
    updated_at                DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_instance_schedule_date (schedule_id, flight_date),
    KEY idx_instances_route_date (origin_airport_id, destination_airport_id, departure_utc),
    KEY idx_instances_airline (airline_id),
    KEY idx_instances_status (status),
    CONSTRAINT fk_instance_schedule FOREIGN KEY (schedule_id) REFERENCES flight_schedules (id)
);
```

`idx_instances_route_date` is the index the whole platform's core query depends on: "flights from X to Y around date Z". Get the column order right — `origin, destination, departure_utc`, matching the order search actually filters in — or the index won't be used the way you expect.

MySQL's `TIMESTAMP` stores in UTC and converts on read according to the session zone; pin `serverTimezone=UTC` in the JDBC URL (as in every other service's `application.yml` here) so there's no ambiguity between what Java sends and what MySQL stores.

---

## 11. Feign — consuming two services

Same mechanics as Airline Service's `UserClient` — `FeignRequestInterceptor`, `FeignErrorDecoder`, per-client timeouts — applied twice. The new question is what to do when a request needs both and only one fails.

```java
@FeignClient(name = "airline-service", configuration = FeignConfig.class)
public interface AirlineClient {
    @GetMapping("/api/airline/{id}") AirlineResponse getAirlineById(@PathVariable Long id);
    @GetMapping("/api/aircraft/{id}") AircraftResponse getAircraftById(@PathVariable Long id);
}

@FeignClient(name = "location-service", configuration = FeignConfig.class)
public interface LocationClient {
    @GetMapping("/api/airport/{id}") AirportResponse getAirportById(@PathVariable Long id);
}
```

**Sequencing the checks.** Fail fast and cheap before failing slow and expensive: validate what you can locally first (payload shape, `originId != destinationId`), then make the remote calls in an order that fails on the most likely problem first. In practice: airline/aircraft ownership before airport validity, since an owner creating a flight for the wrong aircraft is a more common mistake than a stale airport id.

**What if Location Service is down but Airline Service is up?** The flight-creation request as a whole fails — you cannot create a route to an unverified airport — but the *error* should say which dependency failed: `503 LOCATION_SERVICE_UNAVAILABLE`, not a generic `503 REMOTE_ERROR`. Give each `RemoteServiceException` a `service` field (`"airline-service"` / `"location-service"`) set by the calling code, not guessed from the exception type, so the message is always accurate.

**Don't call the same remote id twice in one request.** If both `originAirportId` and a later validation step would resolve the same airport, resolve once and reuse the result. Easy to get wrong once you have two Feign clients and four call sites in one method.

---

## 12. Schedule → instance generation algorithm

The one piece of real algorithmic logic in this service. Written out fully because getting the edge cases right matters more than getting the happy path right.

**Inputs:** `scheduleId`, `fromDate`, `toDate` (both inclusive, `fromDate <= toDate`, and both must fall within `[schedule.validFrom, schedule.validTo]` — reject the request otherwise rather than silently clamping).

**Algorithm:**

```
schedule = load(scheduleId), check ownership
flight = schedule.flight
origin = LocationClient.getAirport(flight.originAirportId)      // resolved once
dest   = LocationClient.getAirport(flight.destinationAirportId) // resolved once

candidateDates = [ d for d in fromDate..toDate
                    if d.dayOfWeek in schedule.operatingDays ]

existingDates = flightInstanceRepository
                  .findByScheduleIdAndFlightDateIn(scheduleId, candidateDates)
                  .map(FlightInstance::getFlightDate)
                  .toSet()

newDates = candidateDates - existingDates

newInstances = []
for d in newDates:
    departureUtc = toUtc(d, schedule.departureTime, origin.timezone)
    arrivalUtc   = toUtc(d.plusDays(schedule.arrivalDayOffset), schedule.arrivalTime, dest.timezone)
    duration     = minutesBetween(departureUtc, arrivalUtc)
    if duration <= 0: throw InvalidScheduleException(...)   // abort the whole batch
    newInstances.add(FlightInstance{ ..., status = SCHEDULED })

flightInstanceRepository.saveAll(newInstances)   // one batch insert, one transaction
return GenerationResult(generated = newInstances.size(), skipped = existingDates.size())
```

**Design decisions inside this, explained:**

- **Idempotent by construction, not by luck.** Re-running generation over an overlapping window returns `skipped` for dates that already exist rather than erroring or duplicating. This matters because "extend the schedule by another three months" is a real, expected operation — an owner shouldn't have to remember exactly which dates were already generated.
- **Abort the whole batch on one bad date, don't partially commit.** If `arrivalDayOffset` is wrong and duration computes negative for every date, you want one clear error, not 90 successfully-inserted broken instances and a confusing partial failure. The whole method is `@Transactional`.
- **Resolve airports once, outside the loop.** A naive version calls Location Service once per candidate date — for a 6-month daily schedule that's ~180 identical Feign calls for data that doesn't change within the request. Resolve before the loop, always.
- **Cap the range.** A malicious or mistaken `toDate` ten years out generates an unbounded number of rows in one request. Reject ranges beyond some sane limit — 400 days is generous for this project — with `400 GENERATION_RANGE_TOO_LARGE`.
- **`saveAll` as one batch, not N individual saves.** Individual `save()` calls in a loop mean N round trips to MySQL; `saveAll` (with `hibernate.jdbc.batch_size` configured) batches the inserts. For 180 rows this is a minor optimisation; it's the habit that matters once you're generating thousands.

---

## 13. API contract

Base URL through the gateway: `http://localhost:8080`

### 13.1 Flight (route) endpoints

**`POST /api/flight`** — owner only
```json
{
  "flightNumber": "6E-2341",
  "originAirportId": 1,
  "destinationAirportId": 2,
  "defaultAircraftId": 5
}
```
No `airlineId` — resolved from token. Response `201` includes nested `origin`/`destination` airport summaries and an `airline` summary, resolved via Feign at creation time and denormalised into the stored row (so subsequent reads of the flight itself don't re-call Feign either — only the *instances* need the bulk-resolve treatment at scale, but a single flight read can afford one-time resolution on write).

| Method | Endpoint | Notes |
|---|---|---|
| `GET` | `/api/flight/{id}` | Public detail |
| `GET` | `/api/flight/airline` | Owner's own routes |
| `PUT` | `/api/flight/{id}` | Own flight; `flightNumber`/`airlineId` immutable |
| `POST` | `/api/flight/status/{id}` | `ACTIVE`/`INACTIVE` toggle — blocks new schedules when `INACTIVE` |
| `DELETE` | `/api/flight/{id}` | Blocked if any schedule exists |

### 13.2 Schedule endpoints

**`POST /api/schedule`**
```json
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
| `flightId` | must exist, owned by caller |
| `departureTime`, `arrivalTime` | `@NotNull` |
| `arrivalDayOffset` | `@Min(-1) @Max(3)` |
| `operatingDays` | `@NotEmpty` |
| `validFrom` / `validTo` | `@NotNull`, `validTo` after `validFrom`, and (service-level) after computing one sample instance, `durationMinutes > 0` |

| Method | Endpoint | Notes |
|---|---|---|
| `GET` | `/api/schedule/{id}` | Public detail |
| `GET` | `/api/schedule/airline` | Owner's schedules |
| `PUT` | `/api/schedule/{id}` | Own schedule; **does not** retroactively change already-generated instances — document this explicitly in the response or reject the edit once instances exist, your choice, but pick one and be consistent |
| `DELETE` | `/api/schedule/{id}` | Blocked once any instance exists |

### 13.3 Flight instance endpoints

**`POST /api/flight-instance`** (generate)
```json
{ "scheduleId": 3, "fromDate": "2026-10-01", "toDate": "2026-12-31" }
```
Response `201`
```json
{ "scheduleId": 3, "generated": 66, "skipped": 0, "rangeDays": 92 }
```

**`POST /api/flight-instance/search`** — the core product endpoint
```json
{
  "originAirportId": 1,
  "destinationAirportId": 2,
  "date": "2026-10-06",
  "cabinClass": "ECONOMY",
  "page": 0,
  "size": 20
}
```
`cabinClass` is accepted here mainly for forward-compatibility with Pricing/Seat filtering later; at this layer it can be ignored or used only to note capacity existence, since seat *availability* isn't this service's data. Document that plainly rather than half-implementing it.

Response — a `PageResponse<FlightInstanceSearchResult>`, each entry:
```json
{
  "id": 101,
  "flightNumber": "6E-2341",
  "airline": { "id": 1, "name": "IndiGo", "code": "6E", "logoUrl": "..." },
  "origin": { "id": 1, "iataCode": "BOM", "name": "...", "city": "Mumbai" },
  "destination": { "id": 2, "iataCode": "DEL", "name": "...", "city": "Delhi" },
  "departureUtc": "2026-10-06T00:30:00Z",
  "departureLocal": "2026-10-06T06:00:00+05:30",
  "arrivalUtc": "2026-10-06T02:45:00Z",
  "arrivalLocal": "2026-10-06T08:15:00+05:30",
  "durationMinutes": 135,
  "status": "SCHEDULED"
}
```

Return **both** UTC and local-zoned times. The frontend displays local; anything doing its own date math (Booking Service, later) wants UTC and should never have to reconstruct it from a zoned string.

| Method | Endpoint | Notes |
|---|---|---|
| `GET` | `/api/flight-instance/{id}` | Public detail, same shape as a search row |
| `PUT` | `/api/flight-instance/{id}` | Owner; status-adjacent fields only |
| `DELETE` | `/api/flight-instance/{id}` | Owner; only while `SCHEDULED` and in the future |

### 13.4 Gateway routes

| Path | Method | Roles |
|---|---|---|
| `/api/flight`, `/api/schedule` | `POST`, `PUT`, `DELETE` | `AIRLINE_OWNER` |
| `/api/flight/airline`, `/api/schedule/airline` | `GET` | `AIRLINE_OWNER` |
| `/api/flight/status/{id}` | `POST` | `AIRLINE_OWNER` |
| `/api/flight-instance` | `POST` (generate) | `AIRLINE_OWNER` |
| `/api/flight-instance/search` | `POST` | any |
| `/api/flight-instance/{id}` | `GET` | any |
| `/api/flight-instance/{id}` | `PUT`, `DELETE` | `AIRLINE_OWNER` |
| everything else `GET` | — | any |

Mind route-literal-vs-path-variable ordering again: `/api/flight/airline` before `/api/flight/{id}`.

---

## 14. The Feign contract you are publishing

Pricing, Seat, and Booking all need `GET /api/flight-instance/{id}` to return enough to work from without a further call:

| Consumer | Needs |
|---|---|
| Pricing | `id`, `airlineId`, `flightNumber`, cabin classes implied by the aircraft (via Airline) |
| Seat | `id`, `aircraftId` (to fetch cabin capacities from Airline Service) |
| Booking | `id`, `status` (must be `SCHEDULED`/`DELAYED`/`BOARDING` to book), `departureUtc` (to reject booking a departed flight) |

Add a bulk variant early rather than late: `GET /api/flight-instance/bulk?ids=101,102,103`. Booking Service, once it exists, will often need to check several instances (a multi-leg or multi-passenger booking flow) and you already know from §8.4 that "one call per id" doesn't scale on the search path — the same is true for every consumer of this endpoint.

---

## 15. Error handling

| Exception | Status | Code |
|---|---|---|
| `MethodArgumentNotValidException` | 400 | `VALIDATION_FAILED` |
| `originAirportId == destinationAirportId` | 400 | `INVALID_ROUTE` |
| Generation range too large | 400 | `GENERATION_RANGE_TOO_LARGE` |
| `AccessDeniedException` / ownership | 403 | `NOT_YOUR_FLIGHT` / `NOT_YOUR_SCHEDULE` |
| `AIRCRAFT_NOT_OWNED` | 403 | aircraft doesn't belong to caller's airline |
| `ResourceNotFoundException` | 404 | `FLIGHT_NOT_FOUND` / `SCHEDULE_NOT_FOUND` / `INSTANCE_NOT_FOUND` |
| Airport not found (remote) | 404 | `ORIGIN_AIRPORT_NOT_FOUND` / `DESTINATION_AIRPORT_NOT_FOUND` |
| `DuplicateResourceException` | 409 | `FLIGHT_NUMBER_EXISTS` |
| Airline not approved | 409 | `AIRLINE_NOT_APPROVED` |
| Airport inactive | 409 | `AIRPORT_NOT_ACTIVE` |
| `InvalidScheduleException` (bad duration) | 409 | `INVALID_SCHEDULE_TIMING` |
| `InvalidStateTransitionException` | 409 | `INVALID_STATUS_TRANSITION` |
| Delete blocked by dependents | 409 | `FLIGHT_HAS_SCHEDULES` / `SCHEDULE_HAS_INSTANCES` |
| `RemoteServiceException` | 503 | `AIRLINE_SERVICE_UNAVAILABLE` / `LOCATION_SERVICE_UNAVAILABLE` |

Distinguishing `ORIGIN_AIRPORT_NOT_FOUND` from `DESTINATION_AIRPORT_NOT_FOUND` (rather than one generic `AIRPORT_NOT_FOUND`) is worth the extra two lines — the owner filling in the form needs to know which field is wrong.

---

## 16. Configuration & Docker

```yaml
server:
  port: 5005

spring:
  application:
    name: flight-ops-service
  datasource:
    url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_flightops_db}?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
  jpa:
    properties:
      hibernate:
        jdbc.batch_size: 50
        order_inserts: true
  cloud:
    openfeign:
      client:
        config:
          default:
            connectTimeout: 3000
            readTimeout: 5000
          airline-service:
            readTimeout: 3000
          location-service:
            readTimeout: 3000

eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://localhost:8761/eureka}
  instance:
    prefer-ip-address: true
```

`hibernate.jdbc.batch_size` + `order_inserts` is what makes the generation endpoint's `saveAll` actually batch at the JDBC level instead of silently issuing one `INSERT` per row despite the single Java call.

Compose: own `mysql-flightops` container, healthcheck-gated `depends_on` on both `airline-service` and `location-service` in addition to its own MySQL and Eureka.

---

## 17. Implementation order (build checklist)

- [ ] **1.** Module + dependencies (web, jpa, validation, security, eureka-client, openfeign, mysql, lombok).
- [ ] **2.** `application.yml`, MySQL, clean boot.
- [ ] **3.** Enums, `FlightInstanceStatus` transition map, unit-tested in isolation.
- [ ] **4.** `Flight`, `FlightSchedule` (+ `schedule_operating_days`), `FlightInstance` entities. Verify all constraints, especially `uk_instance_schedule_date`.
- [ ] **5.** Repositories.
- [ ] **6.** `AirlineClient`, `LocationClient`, local DTOs, interceptor, error decoder — copy the pattern from Airline Service, adapt for two clients.
- [ ] **7.** `FlightService` + `FlightController`: create (with the four-call validation chain), read, update, status toggle, delete-guard. Test standalone on `:5005` with both dependencies **up**.
- [ ] **8.** Kill each dependency in turn (`docker stop airline-service`, then `docker stop location-service`) and confirm the *correct* one is named in the `503` response.
- [ ] **9.** `ScheduleService` + `ScheduleController`. No Feign calls needed here beyond what Flight already validated — a schedule references an existing, already-verified flight.
- [ ] **10.** `InstanceGenerationService` in isolation — write it as close to a pure function as you can, and unit-test the date math (including a westbound date-line case and a same-day-arrival long-haul case) **before** wiring it to the repository.
- [ ] **11.** Wire generation to the repository + idempotency check + batch insert. Test: generate, generate again over an overlapping range, confirm `skipped` is correct and no duplicate rows exist.
- [ ] **12.** `FlightInstanceRepository` + `Specification` for search filters (origin, destination, date, status, airline).
- [ ] **13.** Search endpoint + the bulk-enrichment response assembler (§8.4) — build the `/bulk` endpoints on Airline/Location Service first if they don't exist yet.
- [ ] **14.** Status transition endpoint for instances; test the full matrix.
- [ ] **15.** Ownership checks across every owner-facing endpoint — create a second owner, confirm zero cross-owner access, same discipline as Airline Service.
- [ ] **16.** Eureka on, confirm at `:8761`.
- [ ] **17.** Gateway routes, mind ordering. Full re-test through `:8080`.
- [ ] **18.** Dockerfile + compose, full-stack test with five services + gateway + three MySQL containers.

Step 10 is worth calling out on its own: write and test the timezone math with no Spring, no database, no HTTP — just `(LocalDate, LocalTime, ZoneId) → Instant` and a handful of `assertEquals` against known correct answers. It's the part of this service most likely to have a subtle bug, and the cheapest place to catch one is a plain JUnit test, not an end-to-end Postman run.

---

## 18. Testing plan

You need: **owner A** with an `APPROVED` airline and at least one aircraft (from Airline Service), **owner B** likewise, and airports **BOM**/**DEL** (same zone, for the simple cases) plus one pair in different zones if you seeded that in Location Service.

| # | Case | Expect |
|---|---|---|
| 1 | Owner A creates flight, valid route | 201, nested airline/airport summaries present |
| 2 | `originAirportId == destinationAirportId` | 400 `INVALID_ROUTE` |
| 3 | Airline `PENDING` (not yet approved) creates flight | 409 `AIRLINE_NOT_APPROVED` |
| 4 | `aircraftId` belongs to a different airline | 403 `AIRCRAFT_NOT_OWNED` |
| 5 | `originAirportId` = a real but inactive airport | 409 `AIRPORT_NOT_ACTIVE` |
| 6 | `originAirportId` = 99999 | 404 `ORIGIN_AIRPORT_NOT_FOUND` |
| 7 | **Stop Location Service**, create flight | 503 `LOCATION_SERVICE_UNAVAILABLE`, not a hang |
| 8 | **Stop Airline Service**, create flight | 503 `AIRLINE_SERVICE_UNAVAILABLE` |
| 9 | Owner A creates schedule, BOM→BOM-zone route, dep 06:00 arr 08:15, offset 0 | 201, and a generated instance later shows `durationMinutes = 135` |
| 10 | Same but cross-zone route, correct `arrivalDayOffset` | Generated instance duration is positive and matches expectation |
| 11 | Cross-zone route with **wrong** `arrivalDayOffset` (duration computes negative) | 409 `INVALID_SCHEDULE_TIMING` at generation time |
| 12 | Generate instances for a 90-day range, 4 operating days/week | `generated` ≈ 51 (90 × 4/7, rounded to actual weekday count) |
| 13 | Generate again over an overlapping 30-day window | `generated` = only the new dates, `skipped` = the rest, **no duplicate rows in the DB** |
| 14 | Generate with `toDate` 500 days out | 400 `GENERATION_RANGE_TOO_LARGE` |
| 15 | Search by origin+destination+date | Only matching, non-cancelled instances by default |
| 16 | Search result count matches DB count for that filter | Confirms the Specification, not just the happy path |
| 17 | Cancel an instance, search again | It no longer appears in default search results |
| 18 | Transition `ARRIVED → BOARDING` | 409 `INVALID_STATUS_TRANSITION` |
| 19 | **Owner B**: `PUT /api/flight/{A's flight id}` | 403/404, never 200 |
| 20 | **Owner B**: `GET /api/schedule/airline` | Returns only B's schedules |
| 21 | Delete a flight that has a schedule | 409 `FLIGHT_HAS_SCHEDULES` |
| 22 | Delete a schedule that has instances | 409 `SCHEDULE_HAS_INSTANCES` |
| 23 | `GET /api/flight-instance/{id}` response | Contains both `departureUtc` and `departureLocal`, and they represent the same instant |
| 24 | Search page size 20, total 51 matches | 3 pages, `last:false/false/true` correctly |

Tests 7, 8, 10, 11, 13 are the ones unique to this service's actual risk profile — the rest repeat patterns you've already proven in earlier services. If time is short, prioritise those five.

---

## 19. Common mistakes to avoid

1. **Naive `LocalTime` subtraction for duration** instead of converting both ends to `Instant` via their respective zones first. Silently wrong for every cross-timezone route and wrong twice a year even for same-zone routes if you use a fixed offset instead of an IANA id.
2. **Forgetting `arrivalDayOffset`.** No way to recover this after the fact from two bare `LocalTime`s — it has to be explicit input, validated by the resulting duration being positive.
3. **Resolving airports/aircraft inside the generation loop** instead of once before it — turns a cheap operation into hundreds of redundant Feign calls.
4. **Generation not idempotent** — re-running over an overlapping range either errors confusingly or silently duplicates rows. The unique constraint plus the pre-check together are what make it safe.
5. **Unbounded generation range.** One request, unbounded row count.
6. **Search doing a Feign call per result row.** Kills the endpoint's latency the moment result sets aren't trivially small. Denormalise on write, bulk-enrich on read.
7. **Storing `LocalDateTime` instead of `Instant`/`TIMESTAMP` for UTC instants** — silently loses timezone information and makes every downstream comparison ambiguous.
8. **Ownership check assumed to be a JPA relationship path** the way `Airport → City` was in Location Service. It isn't — `airlineId` here is a foreign id in another database, so the check is explicit application code, not a derived query.
9. **One generic `503 REMOTE_ERROR`** instead of naming which of the two dependencies actually failed.
10. **Route ordering** — `/api/flight/airline` after `/api/flight/{id}` in the controller or the gateway.
11. **Hard-deleting a flight instance** that already has fares (Pricing) or seats (Seat) or bookings pointed at it. Cancel, don't delete, once anything downstream could reference it.
12. **`cabinClass` in search silently doing nothing** without saying so — half-implemented filters are worse than absent ones because they look like they worked.

---

## 20. What "done" looks like

- Six services up: user, location, airline, flight-ops, gateway, Eureka — five MySQL containers.
- All 24 test cases pass through `:8080`.
- Stopping either Airline Service or Location Service produces a `503` naming the correct dependency, within the configured timeout — never a hang, never a `500`.
- A schedule spanning a timezone change or a date-line crossing produces flight instances with correct, positive `durationMinutes`, verified against a hand-calculated expected value for at least one case.
- Regenerating over an overlapping date range produces zero duplicate instances.
- Owner B cannot read or write a single one of owner A's flights, schedules, or instances.
- You have written down, ready for Pricing and Seat: **one `flightInstanceId` in status `SCHEDULED`, with a known `aircraftId` and known cabin capacities from Airline Service.**

---

### What comes next, and why

**Pricing Service (5006)** and **Seat Service (5007)** are both natural next steps and both consume this service plus Airline Service; build whichever you find more motivating first, since neither depends on the other. Pricing is the simpler of the two — it attaches fares to a `flightInstanceId` and mostly repeats patterns you already know. Seat Service is closer in spirit to this one: it has its own generation step (seat maps → seat instances per flight instance, mirroring schedule → flight instances here) and its own state machine (`AVAILABLE → HELD → BOOKED`, with an expiry job for stale holds), which is the first place the project deals with concurrency — two users trying to hold the same seat at once — a problem this service never had to face because nothing here is contended.
