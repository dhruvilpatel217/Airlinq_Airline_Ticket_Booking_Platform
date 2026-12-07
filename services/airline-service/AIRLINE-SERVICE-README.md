# AirLinq — Airline Service (Airlines & Aircraft)

> Port: **5002** · Database: **airlinq_airline_db** · Registers with: **Eureka (8761)** · Exposed publicly only through: **API Gateway (8080)**
>
> Build this **after** User Service and Location Service, **before** Flight Ops.

This is the first service in AirLinq that **calls another service**. Everything you've built so far was a leaf provider. Airline Service consumes User Service over OpenFeign, which introduces a whole category of problems that CRUD alone never surfaces: header propagation, remote failures, timeouts, and the question of what your service should do when a dependency is down.

It's also the first service with a **state machine** and with **real ownership rules** — the place where a bug means one airline owner can edit another's fleet.

---

## Table of Contents

1. [Scope — what this service owns](#1-scope--what-this-service-owns)
2. [What's new compared to the previous two services](#2-whats-new-compared-to-the-previous-two-services)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [Actors & authorization model](#4-actors--authorization-model)
5. [The ownership rule (read this twice)](#5-the-ownership-rule-read-this-twice)
6. [Airline status lifecycle](#6-airline-status-lifecycle)
7. [Domain model & the decisions inside it](#7-domain-model--the-decisions-inside-it)
8. [Low Level Design (LLD)](#8-low-level-design-lld)
9. [Database design](#9-database-design)
10. [Feign — calling User Service properly](#10-feign--calling-user-service-properly)
11. [API contract](#11-api-contract)
12. [The Feign contract you are publishing](#12-the-feign-contract-you-are-publishing)
13. [Error handling](#13-error-handling)
14. [Configuration & Docker](#14-configuration--docker)
15. [Implementation order (build checklist)](#15-implementation-order-build-checklist)
16. [Testing plan](#16-testing-plan)
17. [Common mistakes to avoid](#17-common-mistakes-to-avoid)
18. [What "done" looks like](#18-what-done-looks-like)

---

## 1. Scope — what this service owns

**In scope**

| Capability | Actor | Notes |
|---|---|---|
| Create airline | Airline owner | One airline per owner, starts `PENDING` |
| Read own airline | Airline owner | By token identity, no id in the URL |
| Update own airline | Airline owner | Profile fields only, never status |
| Approve / suspend / ban | System admin | Status transitions with audit trail |
| List airlines | Admin / any | Full list for admin, active-only dropdown for clients |
| Aircraft CRUD | Airline owner | Scoped to the owner's own airline |
| Cabin-class seat capacity | Airline owner | Feeds Seat Service's seat maps |
| Aircraft status | Airline owner | `ACTIVE` / `MAINTENANCE` / `RETIRED` |

**Out of scope**

- Flights, schedules, routes — Flight Ops Service.
- Seat maps and individual seats — Seat Service. This service stores *how many* seats per cabin class; Seat Service decides *where they are*.
- Fares — Pricing Service.
- Anything about users beyond validating an owner id.

**Consumers**

| Consumer | Why it calls |
|---|---|
| Flight Ops (5005) | Confirm the airline is `APPROVED` and the aircraft belongs to it before creating a flight |
| Pricing (5006) | Resolve airline for fare ownership checks |
| Seat (5007) | Read aircraft cabin capacities when generating a seat map |
| Client | Airline dropdown, logos on search results |

Three services depend on this one. The response DTOs you design here are load-bearing.

---

## 2. What's new compared to the previous two services

| Concept | First appears here | Why it matters |
|---|---|---|
| **Feign client** | `UserClient` → User Service | Remote calls fail in ways local calls don't |
| **Header propagation** | `RequestInterceptor` | Feign does *not* forward `X-User-*` automatically |
| **`ErrorDecoder`** | Translating `FeignException` | A remote 404 should become a meaningful local error, not a 500 |
| **Ownership scoping** | Every owner-facing endpoint | Prevents the most common real-world API vulnerability |
| **State machine** | Airline status | Not every transition is legal |
| **Parent-child aggregate** | Airline → Aircraft → capacities | Two levels of ownership to enforce |
| **Audit fields** | `approvedBy`, `statusReason` | Admin actions must be traceable |

If Location Service was about doing CRUD cleanly, this one is about doing **distributed** CRUD cleanly.

---

## 3. High Level Design (HLD)

### 3.1 Position in the platform

```
                    Client
                      |
                      v
              API Gateway :8080
                      |
        +-------------+--------------+
        |                            |
        v                            v
  User Service :5001  <----Feign---- Airline Service :5002
        ^                            |         ^
        |                            v         |
        |                   MySQL: airline_db  |
        |                                      | Feign
        |                          +-----------+-----------+
        |                          |           |           |
        |                   Flight Ops    Pricing       Seat
        |                     :5005        :5006        :5007
        |                          |
        +--------------------------+ (none of these call User directly)

  Location Service :5004 is a sibling leaf — Airline Service does NOT call it.
```

Note the shape: Airline Service is **both** a consumer (of User) and a provider (to three services). That's the typical middle-tier position, and it's where a slow dependency turns into a cascading failure — the reason Resilience4j is on the Future Improvements list.

### 3.2 Create-airline flow — the first Feign call

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant G as API Gateway
    participant A as Airline Service
    participant U as User Service
    participant DB as MySQL

    O->>G: POST /api/airline (Bearer owner token)
    G->>G: verify JWT, role must be AIRLINE_OWNER
    G->>A: forward + X-User-Id: 7, X-User-Role: AIRLINE_OWNER
    A->>A: @Valid on CreateAirlineRequest
    A->>DB: existsByOwnerId(7)
    alt owner already has an airline
        A-->>O: 409 AIRLINE_ALREADY_EXISTS_FOR_OWNER
    else
        A->>U: GET /api/users/7  (Feign, headers propagated)
        alt User Service 404
            U-->>A: 404
            A->>A: ErrorDecoder -> OwnerNotFoundException
            A-->>O: 404 OWNER_NOT_FOUND
        else User Service unreachable
            A->>A: FeignException / timeout
            A-->>O: 503 USER_SERVICE_UNAVAILABLE
        else ok
            U-->>A: {id:7, role:"AIRLINE_OWNER", status:"ACTIVE"}
            A->>A: assert role == AIRLINE_OWNER && status == ACTIVE
            A->>DB: existsByCode("6E")
            A->>DB: INSERT airline (status = PENDING)
            A-->>O: 201 AirlineResponse
        end
    end
```

Four distinct failure paths before the happy one. That ratio is normal for a service with a remote dependency, and handling each explicitly is most of what separates this from the CRUD you've already written.

### 3.3 Create-aircraft flow — two-level ownership

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant A as Airline Service
    participant DB as MySQL

    O->>A: POST /api/aircraft + X-User-Id: 7
    A->>DB: findByOwnerId(7)
    alt no airline
        A-->>O: 404 AIRLINE_NOT_FOUND
    else airline.status != APPROVED
        A-->>O: 409 AIRLINE_NOT_APPROVED
    else
        A->>DB: existsByRegistrationNumber("VT-ANA")
        A->>A: validate capacities: >=1 class, all > 0
        A->>A: totalSeats = sum(capacities)
        A->>DB: INSERT aircraft + cabin_capacities (one transaction)
        A-->>O: 201 AircraftResponse
    end
```

The aircraft request carries **no `airlineId`**. It's derived from the token. Section 5 explains why that isn't a convenience.

---

## 4. Actors & authorization model

| Endpoint | Gateway role | Additional service-level rule |
|---|---|---|
| `POST /api/airline` | `AIRLINE_OWNER` | Owner must not already have one |
| `GET /api/airline/admin` | `AIRLINE_OWNER` | Resolves by token id |
| `PUT /api/airline` | `AIRLINE_OWNER` | Own airline only |
| `DELETE /api/airline/{id}` | `SYSTEM_ADMIN` | Blocked if aircraft exist |
| `GET /api/airline/{id}` | any authenticated | Non-admins see a reduced view |
| `GET /api/airline/all` | `SYSTEM_ADMIN` | Full detail, all statuses |
| `GET /api/airline/dropdown` | any authenticated | `APPROVED` only, minimal fields |
| `POST /api/airline/{id}/approve\|suspend\|ban` | `SYSTEM_ADMIN` | Legal transitions only |
| `POST /api/aircraft` | `AIRLINE_OWNER` | Airline must be `APPROVED` |
| `GET /api/aircraft/all` | `AIRLINE_OWNER` | Own fleet only |
| `GET /api/aircraft/{id}` | any authenticated | Owner or admin for full detail |
| `PUT` / `DELETE /api/aircraft/{id}` | `AIRLINE_OWNER` | Own aircraft only |

`GET /api/airline/{id}` being readable by anyone is deliberate — a passenger seeing a flight needs the airline name and logo. But a passenger must not see the owner's contact email or the ban reason. Return a different DTO based on the caller's role, or strip fields in the mapper. Don't return one fat object and hope the frontend hides things.

---

## 5. The ownership rule (read this twice)

The single most important security property of this service:

> **An airline owner may only ever read or modify resources belonging to their own airline, and the airline is resolved from the token — never from the request.**

Look at the endpoint list again. `PUT /api/airline` has no `{id}`. `POST /api/aircraft` has no `airlineId` in the body. `GET /api/aircraft/all` has no filter parameter. In every case the service does:

```java
Long ownerId = currentUserId();                       // from X-User-Id
Airline airline = airlineRepository.findByOwnerId(ownerId)
        .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));
```

### Why this matters

The alternative design — `PUT /api/airline/{id}` where the service loads airline `{id}` and updates it — is **Insecure Direct Object Reference (IDOR)**, consistently one of the most common vulnerabilities in real APIs. The gateway checked that you're *an* airline owner. It has no idea whether you own airline 3. If the service doesn't check, owner 7 sends `PUT /api/airline/3` and edits a competitor's record. Nothing in the token stops them; the token is perfectly valid.

Designing the id out of the URL removes the class of bug entirely rather than relying on remembering the check.

### Where you can't design it out

`PUT /api/aircraft/{id}` genuinely needs the id — an owner has many aircraft. So the check has to be explicit:

```java
Aircraft aircraft = aircraftRepository.findById(id)
        .orElseThrow(() -> new ResourceNotFoundException("AIRCRAFT_NOT_FOUND"));

if (!aircraft.getAirline().getOwnerId().equals(currentUserId())) {
    throw new AccessDeniedException("NOT_YOUR_AIRCRAFT");
}
```

Write this as one private helper — `loadOwnedAircraft(Long id)` — and use it in every owner-facing aircraft method. A helper is a lot harder to forget than four copies of an `if`.

**Subtlety worth knowing:** returning `403 NOT_YOUR_AIRCRAFT` confirms to an attacker that aircraft 42 exists. Returning `404` for both "doesn't exist" and "not yours" leaks nothing. For an internal B2B API `403` is clearer and acceptable; for anything public, prefer `404`. Same reasoning as the identical login error messages in User Service.

---

## 6. Airline status lifecycle

```
                  create
                    |
                    v
                PENDING
                 /     \
        approve /       \ ban
               v         v
           APPROVED --> BANNED
            ^    |        ^
    approve |    | suspend|
            |    v        |
          SUSPENDED ------+
                    ban
```

| From | approve | suspend | ban |
|---|---|---|---|
| `PENDING` | → `APPROVED` | ✗ 409 | → `BANNED` |
| `APPROVED` | ✗ 409 already | → `SUSPENDED` | → `BANNED` |
| `SUSPENDED` | → `APPROVED` (reinstate) | ✗ 409 already | → `BANNED` |
| `BANNED` | ✗ 409 terminal | ✗ 409 | ✗ 409 already |

`BANNED` is terminal. If you want reinstatement later, add an explicit `unban` endpoint rather than quietly permitting `approve` — an irreversible action should look irreversible in the API.

### Implementing it

Don't scatter `if (status == ...)` through the service. Put the rules on the enum:

```java
public enum AirlineStatus {
    PENDING, APPROVED, SUSPENDED, BANNED;

    private static final Map<AirlineStatus, Set<AirlineStatus>> ALLOWED = Map.of(
        PENDING,   EnumSet.of(APPROVED, BANNED),
        APPROVED,  EnumSet.of(SUSPENDED, BANNED),
        SUSPENDED, EnumSet.of(APPROVED, BANNED),
        BANNED,    EnumSet.noneOf(AirlineStatus.class)
    );

    public boolean canTransitionTo(AirlineStatus target) {
        return ALLOWED.get(this).contains(target);
    }
}
```

Then one guard in the service: `if (!current.canTransitionTo(target)) throw new InvalidStateTransitionException(current, target);`

This pattern reappears for flight status, booking status, payment status, and seat status. Getting it right once here saves you four times.

### What status actually controls

| Status | Can add aircraft | Appears in dropdown | Flights can be created | Existing flights |
|---|---|---|---|---|
| `PENDING` | ✗ | ✗ | ✗ | n/a |
| `APPROVED` | ✓ | ✓ | ✓ | bookable |
| `SUSPENDED` | ✗ | ✗ | ✗ | visible, not bookable |
| `BANNED` | ✗ | ✗ | ✗ | should be cancelled |

The last column is a genuine cross-service problem: suspending an airline doesn't automatically stop Flight Ops from selling seats, because Flight Ops caches nothing and checks nothing unless you tell it to. **The rule to carry forward:** Flight Ops must call this service and verify `APPROVED` at flight-creation time, and Booking Service should verify it again at booking time. Write that requirement down now — it's the kind of thing that's invisible until someone books a seat on a banned airline.

### Audit trail

Every status change writes `statusReason` (required for suspend and ban, optional for approve), `statusChangedBy` (the admin's user id from `X-User-Id`), and `statusChangedAt`. An admin action with no record of who did it and why is not an admin action, it's an anomaly.

---

## 7. Domain model & the decisions inside it

### 7.1 Airline

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `name` | String(150) | "IndiGo" |
| `code` | String(2) | IATA airline code, unique, uppercase: `6E`, `AI`, `UK` |
| `icaoCode` | String(3) | Unique when present, nullable: `IGO`, `AIC` |
| `ownerId` | Long | **Unique.** FK-in-spirit to User Service |
| `logoUrl` | String(255) | Nullable |
| `contactEmail` | String(150) | |
| `contactPhone` | String(20) | |
| `countryCode` | String(2) | ISO alpha-2 |
| `description` | String(500) | Nullable |
| `status` | AirlineStatus | |
| `statusReason` | String(255) | Nullable |
| `statusChangedBy` | Long | Nullable, admin user id |
| `statusChangedAt` | LocalDateTime | Nullable |
| `createdAt` / `updatedAt` | LocalDateTime | |

### 7.2 Aircraft

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `airline` | Airline | `@ManyToOne(LAZY)`, not null |
| `registrationNumber` | String(10) | Unique, uppercase: `VT-ANA` |
| `model` | String(100) | "Boeing 737-800" |
| `manufacturer` | String(50) | "Boeing" |
| `totalSeats` | Integer | **Derived** — sum of capacities |
| `status` | AircraftStatus | `ACTIVE` / `MAINTENANCE` / `RETIRED` |
| `active` | boolean | Soft-delete flag |
| `createdAt` / `updatedAt` | LocalDateTime | |

### 7.3 AircraftCabinCapacity

| Field | Type |
|---|---|
| `id` | Long |
| `aircraft` | Aircraft `@ManyToOne(LAZY)` |
| `cabinClass` | CabinClass enum |
| `seatCount` | Integer |

Unique on `(aircraft_id, cabin_class)`.

`CabinClass` — `ECONOMY`, `PREMIUM_ECONOMY`, `BUSINESS`, `FIRST`. **This enum must be identical in Pricing Service, Seat Service, and Booking Service.** It's the strongest argument for the `airlinq-common` module: four services agreeing on four string constants by convention is a bug waiting to happen. If you decided against the shared module, at minimum keep the string values identical and document that they're a contract.

### 7.4 Three decisions worth understanding

**Why a child table for capacities instead of four columns?**

Four nullable columns (`economySeats`, `businessSeats`, …) are simpler to write and fine until someone adds a fifth cabin class, at which point it's a schema migration plus changes in four services. The child table costs one join and makes `GET capacities for aircraft 5` a natural query — which is exactly what Seat Service will ask for when generating a seat map.

There's a real counter-argument: for a fixed set of four classes that will never change, columns are simpler and faster. I'd still take the child table here, mostly because it forces you to practise a `@OneToMany` with cascade — which you'll need again for booking passengers.

**Why is `totalSeats` stored when it's derivable?**

Denormalisation, deliberately. Flight Ops and Seat Service ask "how many seats on this aircraft" constantly and don't care about the breakdown. Recomputing a sum across a child table on every read is wasteful.

The cost of denormalisation is that it can go stale. So: **never accept `totalSeats` from the client.** Compute it in the service on every create and update, inside the same transaction as the capacities. If the request body contains it, ignore the field or reject the request.

**Why does `ownerId` have no foreign key?**

Because `users` lives in `airlinq_user_db`, a different database owned by a different service. There is no FK and there cannot be one. That's the cost of the database-per-service pattern, and the Feign call at creation time is what you buy with it — consistency checked at write time rather than enforced by the database.

The uniqueness constraint on `ownerId` **is** enforced locally, because that's this service's own rule: one airline per owner.

---

## 8. Low Level Design (LLD)

### 8.1 Package structure

```
airline-service/
├── Dockerfile
├── pom.xml
└── src/main/java/com/airlinq/airlineservice/
    ├── AirlineServiceApplication.java        // @EnableFeignClients
    │
    ├── config/
    │   ├── SecurityConfig.java               // shared / copied
    │   ├── HeaderAuthenticationFilter.java   // shared / copied
    │   ├── FeignConfig.java                  // interceptor + error decoder + timeouts
    │   └── FeignRequestInterceptor.java      // propagates X-User-*
    │
    ├── client/
    │   ├── UserClient.java                   // @FeignClient("user-service")
    │   ├── dto/UserResponse.java             // local copy of User's DTO
    │   └── FeignErrorDecoder.java
    │
    ├── controller/
    │   ├── AirlineController.java            // /api/airline/**
    │   └── AircraftController.java           // /api/aircraft/**
    │
    ├── service/
    │   ├── AirlineService.java
    │   ├── AircraftService.java
    │   └── impl/
    │       ├── AirlineServiceImpl.java
    │       └── AircraftServiceImpl.java
    │
    ├── repository/
    │   ├── AirlineRepository.java
    │   ├── AircraftRepository.java
    │   └── AircraftCabinCapacityRepository.java
    │
    ├── entity/
    │   ├── Airline.java
    │   ├── Aircraft.java
    │   └── AircraftCabinCapacity.java
    │
    ├── enums/
    │   ├── AirlineStatus.java                // with canTransitionTo()
    │   ├── AircraftStatus.java
    │   └── CabinClass.java                   // MUST match other services
    │
    ├── dto/request/ ... response/ ...
    ├── mapper/
    ├── util/CurrentUser.java                 // reads SecurityContext
    └── exception/
        ├── InvalidStateTransitionException.java   // NEW
        ├── RemoteServiceException.java            // NEW
        ├── OwnershipViolationException.java       // NEW
        └── GlobalExceptionHandler.java
```

### 8.2 Repositories

```java
public interface AirlineRepository extends JpaRepository<Airline, Long> {
    Optional<Airline> findByOwnerId(Long ownerId);
    boolean existsByOwnerId(Long ownerId);
    Optional<Airline> findByCode(String code);
    boolean existsByCode(String code);
    boolean existsByCodeAndIdNot(String code, Long id);
    List<Airline> findByStatus(AirlineStatus status);
    Page<Airline> findAll(Pageable pageable);
}

public interface AircraftRepository extends JpaRepository<Aircraft, Long> {
    List<Aircraft> findByAirlineId(Long airlineId);
    List<Aircraft> findByAirlineIdAndActiveTrue(Long airlineId);
    Optional<Aircraft> findByIdAndAirlineId(Long id, Long airlineId);   // ownership in one query
    boolean existsByRegistrationNumber(String reg);
    boolean existsByRegistrationNumberAndIdNot(String reg, Long id);
    boolean existsByAirlineId(Long airlineId);                          // delete guard
}
```

`findByIdAndAirlineId` is worth noticing — it collapses "load it" and "check you own it" into a single query, and an empty `Optional` naturally becomes a `404`. That's often cleaner than load-then-compare.

### 8.3 `CurrentUser` utility

You now read the caller's identity in nearly every method. Wrap it once:

```java
@Component
public class CurrentUser {
    public Long id() { /* from SecurityContext principal */ }
    public String email() { }
    public Role role() { }
    public boolean isAdmin() { return role() == Role.SYSTEM_ADMIN; }
}
```

Inject it into services. Don't reach for `HttpServletRequest` in the service layer — that couples business logic to the web tier and makes unit tests need a mock request.

### 8.4 Transaction boundaries

`createAircraft` writes to two tables. Annotate the **service** method `@Transactional`, not the repository calls, so aircraft and capacities commit or roll back together. If the capacity insert fails you must not be left with a zero-seat aircraft.

Put `@Transactional(readOnly = true)` on read methods — it lets Hibernate skip dirty-checking and is a free performance win on list endpoints.

One thing to be careful about: **never make a Feign call inside an open transaction if you can avoid it.** A slow remote call holds a database connection for its entire duration, and under load you exhaust the connection pool. In `createAirline`, do the `UserClient` call *before* entering the transactional write method.

---

## 9. Database design

```sql
CREATE TABLE airlines (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    name              VARCHAR(150) NOT NULL,
    code              VARCHAR(2)   NOT NULL,
    icao_code         VARCHAR(3),
    owner_id          BIGINT       NOT NULL,
    logo_url          VARCHAR(255),
    contact_email     VARCHAR(150) NOT NULL,
    contact_phone     VARCHAR(20),
    country_code      VARCHAR(2)   NOT NULL,
    description       VARCHAR(500),
    status            VARCHAR(20)  NOT NULL,
    status_reason     VARCHAR(255),
    status_changed_by BIGINT,
    status_changed_at DATETIME,
    created_at        DATETIME     NOT NULL,
    updated_at        DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_airlines_code (code),
    UNIQUE KEY uk_airlines_icao (icao_code),
    UNIQUE KEY uk_airlines_owner (owner_id),
    KEY idx_airlines_status (status)
);

CREATE TABLE aircrafts (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    airline_id          BIGINT       NOT NULL,
    registration_number VARCHAR(10)  NOT NULL,
    model               VARCHAR(100) NOT NULL,
    manufacturer        VARCHAR(50),
    total_seats         INT          NOT NULL,
    status              VARCHAR(20)  NOT NULL,
    active              BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at          DATETIME     NOT NULL,
    updated_at          DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_aircrafts_reg (registration_number),
    KEY idx_aircrafts_airline (airline_id),
    CONSTRAINT fk_aircrafts_airline FOREIGN KEY (airline_id) REFERENCES airlines (id)
);

CREATE TABLE aircraft_cabin_capacities (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    aircraft_id BIGINT      NOT NULL,
    cabin_class VARCHAR(20) NOT NULL,
    seat_count  INT         NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_capacity_aircraft_class (aircraft_id, cabin_class),
    CONSTRAINT fk_capacity_aircraft FOREIGN KEY (aircraft_id)
        REFERENCES aircrafts (id) ON DELETE CASCADE
);
```

Notes:

- `uk_airlines_owner` is the database-level enforcement of "one airline per owner". Your `existsByOwnerId` check is the friendly error; this constraint is what actually holds under a concurrent double-submit.
- `uk_capacity_aircraft_class` stops an aircraft having two `ECONOMY` rows, which would silently double the seat count.
- `ON DELETE CASCADE` on capacities is safe here and only here — a capacity row has no meaning without its aircraft. Use `cascade = CascadeType.ALL, orphanRemoval = true` on the JPA side to match.
- Table named `aircrafts` because "aircraft" is its own plural and a singular table name reads as a mistake in a schema. Either is defensible; be consistent.

---

## 10. Feign — calling User Service properly

The part of this service that will actually cost you time.

### 10.1 Dependencies and enabling

Add `spring-cloud-starter-openfeign`. Put `@EnableFeignClients` on the main class. Feign resolves `user-service` through Eureka, so **never hardcode a URL** — `http://localhost:5001` works on your machine and breaks in Docker, where the hostname is `user-service` and the instance could move.

### 10.2 The client

```java
@FeignClient(name = "user-service", configuration = FeignConfig.class)
public interface UserClient {

    @GetMapping("/api/users/{id}")
    UserResponse getUserById(@PathVariable("id") Long id);
}
```

`UserResponse` here is a **local copy** in this service's `client/dto` package, not an import from User Service. It only needs the fields you actually use: `id`, `email`, `role`, `status`. Add `@JsonIgnoreProperties(ignoreUnknown = true)` so User Service can add fields without breaking you.

This duplication is intentional and correct. Sharing a DTO jar between services couples their release cycles — you can no longer deploy User Service without recompiling Airline Service, which defeats the point of microservices.

### 10.3 Header propagation — the gotcha

**Feign does not forward incoming headers.** Your service received `X-User-Id: 7`; the outbound Feign call to User Service carries nothing. User Service's `HeaderAuthenticationFilter` finds no identity, Spring Security rejects the request, and you get a `401` that looks like a permissions bug in User Service but isn't.

Fix with a `RequestInterceptor`:

```java
@Component
public class FeignRequestInterceptor implements RequestInterceptor {

    private static final List<String> FORWARDED =
        List.of("X-User-Id", "X-User-Email", "X-User-Role");

    @Override
    public void apply(RequestTemplate template) {
        ServletRequestAttributes attrs =
            (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) return;                       // async / scheduled call
        HttpServletRequest request = attrs.getRequest();
        FORWARDED.forEach(h -> {
            String value = request.getHeader(h);
            if (value != null) template.header(h, value);
        });
    }
}
```

The `attrs == null` guard matters: scheduled jobs and `@Async` methods have no request context, and without the check they throw an NPE that's genuinely confusing to trace.

Every subsequent service that makes Feign calls needs this exact class. Another point for `airlinq-common`.

### 10.4 Error decoding

Default Feign behaviour: any non-2xx becomes a `FeignException`, which your `GlobalExceptionHandler` turns into a `500`. So "you passed an owner id that doesn't exist" — a client error — surfaces as "internal server error". Wrong, and confusing to debug.

```java
public class FeignErrorDecoder implements ErrorDecoder {
    @Override
    public Exception decode(String methodKey, Response response) {
        return switch (response.status()) {
            case 400 -> new RemoteServiceException("REMOTE_BAD_REQUEST", HttpStatus.BAD_REQUEST);
            case 401, 403 -> new RemoteServiceException("REMOTE_FORBIDDEN", HttpStatus.FORBIDDEN);
            case 404 -> new ResourceNotFoundException("OWNER_NOT_FOUND");
            case 500, 502, 503, 504 ->
                new RemoteServiceException("USER_SERVICE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE);
            default -> new RemoteServiceException("REMOTE_ERROR", HttpStatus.BAD_GATEWAY);
        };
    }
}
```

Map that back to sensible statuses in `GlobalExceptionHandler`.

**`503` vs `500` is not a pedantic distinction.** `503` says "the request was fine, a dependency is down, retry later". `500` says "we have a bug". They lead an operator to entirely different places.

### 10.5 Timeouts

Without configured timeouts, a hung User Service means your threads block until the OS gives up — potentially minutes — and your service stops responding to unrelated requests. This is how one slow service takes down three.

```yaml
spring:
  cloud:
    openfeign:
      client:
        config:
          default:
            connectTimeout: 3000
            readTimeout: 5000
            loggerLevel: basic
          user-service:
            readTimeout: 3000
```

Set these on day one, not after you see the failure.

### 10.6 What you're deliberately not building yet

**Resilience4j circuit breakers with fallbacks.** The right next step: after N consecutive failures, stop calling User Service for 30 seconds and fail fast instead of piling up timeouts. It's on the project's Future Improvements list and it belongs there — get the happy path and explicit error handling working first, then add the circuit breaker as a focused piece of work across all the Feign consumers at once.

Worth understanding *why* it matters though, because it's the standard follow-up question: with timeouts alone, a dead dependency still costs you 3 seconds and a thread per request. Under load that's enough to exhaust the pool. The circuit breaker converts a slow failure into a fast one.

---

## 11. API contract

Base URL through the gateway: `http://localhost:8080`

### 11.1 Airline endpoints

**`POST /api/airline`** — owner only

```json
{
  "name": "IndiGo",
  "code": "6E",
  "icaoCode": "IGO",
  "contactEmail": "support@indigo.example",
  "contactPhone": "9876543210",
  "countryCode": "IN",
  "logoUrl": "https://cdn.example.com/6e.png",
  "description": "Low-cost carrier"
}
```

No `ownerId` — it comes from the token. No `status` — it's always `PENDING`. If a client sends either, ignore them silently or reject; never trust them.

| Field | Rules |
|---|---|
| `name` | `@NotBlank`, 2–150 |
| `code` | `@NotBlank`, `@Pattern("^[A-Za-z0-9]{2}$")` — airline codes can contain a digit (`6E`) |
| `icaoCode` | optional, `@Pattern("^[A-Za-z]{3}$")` |
| `contactEmail` | `@NotBlank`, `@Email` |
| `countryCode` | `@NotBlank`, `@Pattern("^[A-Za-z]{2}$")` |
| `logoUrl` | optional, `@URL` or a pattern |

Response `201`
```json
{
  "id": 1,
  "name": "IndiGo",
  "code": "6E",
  "icaoCode": "IGO",
  "ownerId": 7,
  "contactEmail": "support@indigo.example",
  "countryCode": "IN",
  "logoUrl": "https://cdn.example.com/6e.png",
  "status": "PENDING",
  "aircraftCount": 0,
  "createdAt": "2026-09-20T12:00:00"
}
```

| Method | Endpoint | Notes |
|---|---|---|
| `GET` | `/api/airline/admin` | Owner's own airline, full detail. `404` if none yet |
| `GET` | `/api/airline/{id}` | Reduced view for non-owners/non-admins |
| `GET` | `/api/airline/all` | Admin, paginated, `?status=` filter |
| `GET` | `/api/airline/dropdown` | `APPROVED` only → `[{id, name, code, logoUrl}]` |
| `PUT` | `/api/airline` | Own airline. Mutable: name, contact, logo, description. **Immutable: code, ownerId, status** |
| `DELETE` | `/api/airline/{id}` | Admin. `409` if aircraft exist |

**`POST /api/airline/{id}/approve` / `suspend` / `ban`** — admin

```json
{ "reason": "Documents verified" }
```
`reason` is required for `suspend` and `ban`, optional for `approve`. Returns `200` with the updated airline. Illegal transition → `409 INVALID_STATUS_TRANSITION` with both the current and attempted status in the message.

Keep these as three endpoints rather than one `PATCH /status`. The URL then documents the available actions, and each gets its own validation and audit semantics.

### 11.2 Aircraft endpoints

**`POST /api/aircraft`** — owner only
```json
{
  "registrationNumber": "VT-ANA",
  "model": "Airbus A320neo",
  "manufacturer": "Airbus",
  "status": "ACTIVE",
  "capacities": [
    { "cabinClass": "ECONOMY", "seatCount": 168 },
    { "cabinClass": "BUSINESS", "seatCount": 12 }
  ]
}
```

Validation:

| Field | Rules |
|---|---|
| `registrationNumber` | `@NotBlank`, `@Pattern("^[A-Z0-9-]{4,10}$")`, unique |
| `model` | `@NotBlank`, max 100 |
| `capacities` | `@NotEmpty`, `@Valid` on elements |
| `capacities[].cabinClass` | `@NotNull`, valid enum |
| `capacities[].seatCount` | `@NotNull`, `@Min(1)`, `@Max(1000)` |

Plus two rules that Bean Validation can't express, so they live in the service:

1. No duplicate `cabinClass` in the list → `400 DUPLICATE_CABIN_CLASS`.
2. `totalSeats` = sum, computed server-side, never read from the request.

Response `201`
```json
{
  "id": 1,
  "registrationNumber": "VT-ANA",
  "model": "Airbus A320neo",
  "manufacturer": "Airbus",
  "totalSeats": 180,
  "status": "ACTIVE",
  "active": true,
  "airline": { "id": 1, "name": "IndiGo", "code": "6E" },
  "capacities": [
    { "cabinClass": "ECONOMY", "seatCount": 168 },
    { "cabinClass": "BUSINESS", "seatCount": 12 }
  ],
  "createdAt": "2026-09-20T12:10:00"
}
```

Same principle as airports nesting cities: include the airline summary so Flight Ops doesn't need a second call, and include the capacities so Seat Service gets everything it needs from one request.

| Method | Endpoint | Notes |
|---|---|---|
| `GET` | `/api/aircraft/{id}` | Full detail for owner/admin; reduced otherwise |
| `GET` | `/api/aircraft/all` | Owner's fleet, from the token |
| `PUT` | `/api/aircraft/{id}` | Own aircraft. Replaces the capacity set wholesale |
| `DELETE` | `/api/aircraft/{id}` | Soft delete. Blocked if flights exist — see below |

**Updating capacities is not innocent.** By the time an aircraft is flying, Seat Service has generated seat maps from these numbers and Booking Service has sold seats against them. Changing `ECONOMY` from 168 to 150 invalidates data in two downstream services that have no idea it happened.

Correct answer for now: **allow the edit only while no flight has been created for this aircraft** — but this service can't know that, same cross-service blindness as deleting an airport. Pragmatic approach: allow it, document it as a known limitation, and note in Future Improvements that an `AircraftCapacityChanged` event should notify Seat Service. Be aware of the gap rather than pretending it isn't there.

### 11.3 Gateway routes to add

| Path | Method | Roles |
|---|---|---|
| `/api/airline` | `POST`, `PUT` | `AIRLINE_OWNER` |
| `/api/airline/admin` | `GET` | `AIRLINE_OWNER` |
| `/api/airline/all` | `GET` | `SYSTEM_ADMIN` |
| `/api/airline/{id}/approve\|suspend\|ban` | `POST` | `SYSTEM_ADMIN` |
| `/api/airline/{id}` | `DELETE` | `SYSTEM_ADMIN` |
| `/api/airline/{id}`, `/dropdown` | `GET` | any |
| `/api/aircraft/**` | `POST`, `PUT`, `DELETE` | `AIRLINE_OWNER` |
| `/api/aircraft/**` | `GET` | any |

Route ordering matters: `/api/airline/all` and `/api/airline/admin` must be declared **before** `/api/airline/{id}`, or `{id}` swallows them and you get a type-mismatch error on the literal string `"all"`.

---

## 12. The Feign contract you are publishing

Three services will write clients against you:

```java
@FeignClient(name = "airline-service")
public interface AirlineClient {

    @GetMapping("/api/airline/{id}")
    AirlineResponse getAirlineById(@PathVariable("id") Long id);

    @GetMapping("/api/aircraft/{id}")
    AircraftResponse getAircraftById(@PathVariable("id") Long id);
}
```

What each consumer needs from your response:

| Consumer | Needs | Therefore |
|---|---|---|
| Flight Ops | `status == APPROVED`, aircraft belongs to the airline | `status` on airline; nested `airline.id` on aircraft |
| Seat | `capacities[]` | Always include them on `AircraftResponse` |
| Pricing | airline id + status | Same as Flight Ops |
| Client | `name`, `code`, `logoUrl` | Present in the reduced view too |

**The nested `airline.id` on `AircraftResponse` is the important one.** Flight Ops receives `airlineId = 3, aircraftId = 12` and must verify aircraft 12 actually belongs to airline 3 — otherwise an owner attaches a competitor's aircraft to their flight. One field on your response makes that check a single call instead of two.

Consider adding `GET /api/aircraft/{id}/belongs-to/{airlineId}` returning a boolean if you'd rather make the check explicit. Either works; decide before Flight Ops is written.

---

## 13. Error handling

| Exception | Status | Code |
|---|---|---|
| `MethodArgumentNotValidException` | 400 | `VALIDATION_FAILED` |
| Duplicate cabin class in request | 400 | `DUPLICATE_CABIN_CLASS` |
| `AccessDeniedException` | 403 | `ACCESS_DENIED` |
| `OwnershipViolationException` | 403 | `NOT_YOUR_AIRLINE` / `NOT_YOUR_AIRCRAFT` |
| Owner role check failed | 403 | `USER_NOT_AIRLINE_OWNER` |
| `ResourceNotFoundException` | 404 | `AIRLINE_NOT_FOUND` / `AIRCRAFT_NOT_FOUND` / `OWNER_NOT_FOUND` |
| `DuplicateResourceException` | 409 | `AIRLINE_CODE_EXISTS` / `REGISTRATION_EXISTS` |
| Owner already has an airline | 409 | `AIRLINE_ALREADY_EXISTS_FOR_OWNER` |
| `InvalidStateTransitionException` | 409 | `INVALID_STATUS_TRANSITION` |
| Airline not approved | 409 | `AIRLINE_NOT_APPROVED` |
| Airline has aircraft | 409 | `AIRLINE_HAS_AIRCRAFT` |
| `RemoteServiceException` (5xx) | 503 | `USER_SERVICE_UNAVAILABLE` |
| `RemoteServiceException` (other) | 502 | `REMOTE_ERROR` |

`INVALID_STATUS_TRANSITION` should carry both states in the message — "cannot approve an airline in status BANNED" is immediately actionable; "invalid transition" is not.

**Log every Feign failure at `WARN` with the method key and status.** When Flight Ops mysteriously fails three services deep, these are the log lines that locate the problem.

---

## 14. Configuration & Docker

```yaml
server:
  port: 5002

spring:
  application:
    name: airline-service
  datasource:
    url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_airline_db}?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
  cloud:
    openfeign:
      client:
        config:
          default:
            connectTimeout: 3000
            readTimeout: 5000
            loggerLevel: basic

eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://localhost:8761/eureka}
  instance:
    prefer-ip-address: true

logging:
  level:
    com.airlinq.airlineservice.client: DEBUG   # Feign request/response
```

No JWT secret here either — headers only.

Compose: own `mysql-airline` container, `airlinq_airline_db`, healthcheck-gated `depends_on`, plus `depends_on: user-service`. Note that `depends_on` only sequences *startup*; it doesn't guarantee User Service is ready to serve. That's what your timeouts and `503` handling are for.

---

## 15. Implementation order (build checklist)

- [ ] **1.** Generate the module. Dependencies: web, data-jpa, validation, security, eureka-client, **openfeign**, mysql, lombok.
- [ ] **2.** `application.yml`, MySQL container, clean boot.
- [ ] **3.** Enums first: `AirlineStatus` with `canTransitionTo()`, `AircraftStatus`, `CabinClass`. Unit-test the transition matrix — it's pure logic, trivial to test, and you'll trust it afterwards.
- [ ] **4.** `Airline` entity. Verify the table and the three unique keys.
- [ ] **5.** `Aircraft` + `AircraftCabinCapacity` with cascade and `orphanRemoval`. Verify the composite unique key.
- [ ] **6.** Repositories.
- [ ] **7.** DTOs + validation. Separate create and update request classes — they differ more than you'd expect once immutable fields exist.
- [ ] **8.** `GlobalExceptionHandler` + new exception types.
- [ ] **9.** Copy `SecurityConfig` + `HeaderAuthenticationFilter`; add `CurrentUser`.
- [ ] **10.** Airline create **without** the Feign call — hardcode the owner as valid. Get the CRUD working first.
- [ ] **11.** Now add Feign: `UserClient`, `FeignRequestInterceptor`, `FeignErrorDecoder`, timeouts. Test with User Service **up**, then with it deliberately **stopped** — confirm you get `503`, not a hang or a `500`.
- [ ] **12.** Airline read/update/dropdown, with the reduced-view DTO for non-owners.
- [ ] **13.** Status transition endpoints + audit fields. Test every illegal transition in the matrix.
- [ ] **14.** Aircraft CRUD with capacity handling and derived `totalSeats`.
- [ ] **15.** Ownership enforcement everywhere. Create a **second** owner account and try to touch the first owner's data — this is the test that matters.
- [ ] **16.** Delete guards: airline with aircraft → 409.
- [ ] **17.** Eureka on, confirm at `:8761`.
- [ ] **18.** Gateway routes, minding the ordering rule. Re-test through `:8080`.
- [ ] **19.** Dockerfile + compose, full-stack test.

Step 10 → 11 is the key sequencing decision: **build the service without the remote dependency first.** If you wire Feign in from the start, every failure is ambiguous between your CRUD and your Feign config.

---

## 16. Testing plan

You need three tokens from User Service: **owner A**, **owner B**, and **admin**. Owner B exists purely to prove owner A can't touch their data.

| # | Case | Expect |
|---|---|---|
| 1 | Owner A creates airline | 201, `status: PENDING`, `ownerId` = A |
| 2 | Owner A creates a second airline | 409 `AIRLINE_ALREADY_EXISTS_FOR_OWNER` |
| 3 | Owner B creates airline, same `code` | 409 `AIRLINE_CODE_EXISTS` |
| 4 | Plain `USER` creates airline | 403 at the gateway |
| 5 | Create with a `USER`-role owner id | 403 `USER_NOT_AIRLINE_OWNER` |
| 6 | **Stop User Service**, then create | 503 `USER_SERVICE_UNAVAILABLE` within ~3s |
| 7 | Owner A: `GET /api/airline/admin` | 200, A's airline |
| 8 | Owner B: `GET /api/airline/admin` | 200, B's airline — not A's |
| 9 | Owner A adds aircraft while `PENDING` | 409 `AIRLINE_NOT_APPROVED` |
| 10 | Admin approves A | 200, `APPROVED`, audit fields populated |
| 11 | Admin approves A again | 409 `INVALID_STATUS_TRANSITION` |
| 12 | Admin suspends, then approves | 200 both — reinstatement works |
| 13 | Admin bans, then approves | 409 — `BANNED` is terminal |
| 14 | Suspend with no `reason` | 400 |
| 15 | Owner A adds aircraft, 2 cabin classes | 201, `totalSeats` = sum |
| 16 | Aircraft with `totalSeats: 9999` in body | Ignored; server computes the real sum |
| 17 | Two `ECONOMY` entries in `capacities` | 400 `DUPLICATE_CABIN_CLASS` |
| 18 | `seatCount: 0` | 400 |
| 19 | Empty `capacities` | 400 |
| 20 | Duplicate `registrationNumber` | 409 |
| 21 | **Owner B: `PUT /api/aircraft/{A's aircraft id}`** | 403 / 404 — never 200 |
| 22 | **Owner B: `DELETE /api/aircraft/{A's aircraft id}`** | 403 / 404 |
| 23 | Owner A: `GET /api/aircraft/all` | Only A's fleet |
| 24 | Owner A updates airline, changing `code` | `code` unchanged in the response |
| 25 | Owner A sets `status: APPROVED` via `PUT` | Ignored — status only changes via admin endpoints |
| 26 | Admin deletes an airline with aircraft | 409 `AIRLINE_HAS_AIRCRAFT` |
| 27 | `GET /api/airline/dropdown` as a plain user | Only `APPROVED`, minimal fields, no `contactEmail` |
| 28 | Plain user: `GET /api/airline/{id}` of a banned airline | No `statusReason` in the response |

**Tests 21, 22, 24, 25 are the ones that actually matter.** 1–20 verify the feature works; these verify it can't be abused. If you only have time for a subset, keep these.

Test 6 needs a deliberate `docker stop user-service`. Do it — it's the only way to know your timeout and error decoder are real rather than theoretical.

---

## 17. Common mistakes to avoid

1. **Forgetting the Feign `RequestInterceptor`.** Outbound calls carry no identity, User Service returns `401`, and you'll spend an hour suspecting User Service. This is the number-one time sink in this service.
2. **Hardcoding `url = "http://localhost:5001"` on `@FeignClient`.** Works locally, breaks in Docker, and bypasses Eureka entirely.
3. **Accepting `ownerId` from the request body.** Anyone can then create an airline owned by someone else. It comes from the token, always.
4. **Accepting `status` in create or update.** An owner self-approving is not a feature.
5. **Accepting `totalSeats` from the client.** Compute it.
6. **Taking `{id}` in owner-facing endpoints where the token would do.** IDOR by design.
7. **Checking ownership in the controller.** It'll be missing from one of the six methods within a week. Service layer, one helper.
8. **No Feign timeouts.** One slow dependency exhausts your thread pool.
9. **Feign call inside a `@Transactional` method.** Holds a DB connection for the duration of a network call.
10. **Scattered `if (status == ...)` checks** instead of the transition matrix on the enum.
11. **Sharing a DTO jar with User Service.** Couples deployments; defeats the architecture.
12. **Missing `@JsonIgnoreProperties(ignoreUnknown = true)`** on the client DTO — User Service adds a field and your deserialisation breaks.
13. **Route ordering:** `/api/airline/{id}` declared before `/api/airline/all`.
14. **Returning `500` when User Service is down.** It's a `503`, and the difference tells an operator where to look.
15. **Cascade-deleting aircraft when an airline is deleted.** Flights reference those aircraft ids.

---

## 18. What "done" looks like

- Four services up: user, location, airline, gateway — plus Eureka and three MySQL containers.
- All 28 test cases pass through `:8080`.
- With User Service stopped, airline creation returns `503` within ~3 seconds — no hang, no `500`.
- Owner B cannot read or modify a single one of owner A's resources, by any endpoint.
- Every illegal status transition returns `409` naming both states.
- You have written down, ready for Flight Ops: **one `APPROVED` airline id, one aircraft id belonging to it with known cabin capacities, and two active airport ids from Location Service.**

---

### What comes next, and why

**Flight Ops Service (5005)** is next, and it's the biggest step up in the project. It consumes **two** providers (Airline and Location), which means two Feign clients and the first real question of what to do when one succeeds and the other fails. It introduces the schedule → instance generation model, where one recurring schedule fans out into hundreds of dated flight instances. And it's where the airport timezones you stored in Location Service finally earn their place: converting a local departure time plus a local arrival time into correct UTC instants and a correct duration.

Two things to carry into it from here: Flight Ops must verify the airline is `APPROVED` and that the aircraft belongs to that airline, both at flight-creation time. Neither check can be enforced by a database constraint across service boundaries — they're your responsibility in application code.
