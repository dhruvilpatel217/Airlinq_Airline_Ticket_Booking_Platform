# AirLinq — Airline Service (Airlines & Aircraft)

> Port: **5002** · Database: **airlinq_airline_db** · Registers with: **Eureka (8761)** as `airline-service` · Exposed publicly only through: **API Gateway (8080)**

Airline Service owns airlines, their aircraft and per-cabin seat capacities. It consumes User Service over OpenFeign (wrapped in a Resilience4j circuit breaker and time limiter) and is consumed by Flight Ops, Pricing and Seat services. It enforces an airline status state machine and owner-scoped access to airline and fleet data.

---

## Table of Contents

1. [Scope](#1-scope)
2. [High Level Design (HLD)](#2-high-level-design-hld)
3. [Authorization model](#3-authorization-model)
4. [Ownership rule](#4-ownership-rule)
5. [Airline status lifecycle](#5-airline-status-lifecycle)
6. [Domain model and design decisions](#6-domain-model-and-design-decisions)
7. [Low Level Design (LLD)](#7-low-level-design-lld)
8. [Database design](#8-database-design)
9. [Calling User Service (Feign + Resilience4j)](#9-calling-user-service-feign--resilience4j)
10. [API contract](#10-api-contract)
11. [API consumed by other services](#11-api-consumed-by-other-services)
12. [Error handling](#12-error-handling)
13. [Configuration](#13-configuration)

---

## 1. Scope

| Capability | Actor | Notes |
|---|---|---|
| Create airline | Airline owner | One airline per owner, starts `PENDING` |
| Read own airline | Airline owner | Resolved from the token, no id in the URL |
| Update own airline | Airline owner | Profile fields only; never code, owner or status |
| Approve / suspend / ban | System admin | State-machine transitions with audit fields |
| List airlines | Admin / any | All airlines for admin; `APPROVED` airlines for any user |
| Delete airline | System admin | Hard delete, only if the airline has no aircraft |
| Aircraft CRUD | Airline owner | Scoped to the owner's own airline; delete is soft |
| Cabin-class seat capacity | Airline owner | Seat count per cabin class; `totalSeats` derived |

Flights and schedules belong to Flight Ops Service, seat maps to Seat Service, fares to Pricing Service. This service stores how many seats each cabin class has; Seat Service decides where they are.

**Consumers**

| Consumer | Calls | Purpose |
|---|---|---|
| Flight Ops (5005) | `GET /api/airline/admin`, `GET /api/aircraft/{id}` | Resolve the caller's airline and require `APPROVED`; verify the aircraft belongs to it |
| Pricing (5006) | `GET /api/airline/admin`, `GET /api/aircraft/{id}` | Fare ownership; verify the aircraft has the fare's cabin class |
| Seat (5007) | `GET /api/airline/admin`, `GET /api/aircraft/{id}` | Ownership; read cabin capacities when generating a seat map |

---

## 2. High Level Design (HLD)

### 2.1 Position in the platform

```
                    Client
                      |
                      v
              API Gateway :8080
                      |
        +-------------+--------------+
        |                            |
        v                            v
  User Service :5001  <----Feign---- Airline Service :5002 ---> MySQL: airlinq_airline_db
                                          ^
                                          | Feign (/api/airline/admin, /api/aircraft/{id})
                          +---------------+---------------+
                          |               |               |
                    Flight Ops :5005  Pricing :5006   Seat :5007
```

Airline Service is both a consumer (of User Service) and a provider (to three services). The circuit breaker on the User Service call keeps a slow or failing User Service from tying up request threads here.

### 2.2 Create-airline flow

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant G as API Gateway
    participant A as Airline Service
    participant U as User Service
    participant DB as MySQL

    O->>G: POST /api/airline (Bearer token)
    G->>G: verify JWT
    G->>A: forward + X-User-Id: 7, X-User-Role: AIRLINE_OWNER
    A->>A: @PreAuthorize AIRLINE_OWNER, @Valid CreateAirlineRequest
    A->>U: GET /api/users/7 (Feign via circuit breaker + 2s time limiter, headers propagated)
    alt User Service fails, times out, or circuit open
        A-->>O: 503 USER_SERVICE_UNAVAILABLE
    else role != AIRLINE_OWNER
        A-->>O: 403 ACCESS_DENIED
    else ok
        A->>DB: existsByOwnerId(7)
        alt owner already has an airline
            A-->>O: 409 DUPLICATE_RESOURCE (AIRLINE_ALREADY_EXISTS_FOR_OWNER)
        else
            A->>DB: existsByCode("6E")
            alt code taken
                A-->>O: 409 DUPLICATE_RESOURCE (AIRLINE_CODE_EXISTS)
            else
                A->>DB: INSERT airline (status = PENDING, ownerId = 7)
                A-->>O: 201 AirlineResponse
            end
        end
    end
```

The owner id is always the caller's own id from `X-User-Id`. The User Service call confirms, from the source of truth, that the caller's role is `AIRLINE_OWNER`.

### 2.3 Create-aircraft flow

```mermaid
sequenceDiagram
    participant O as Airline Owner
    participant A as Airline Service
    participant DB as MySQL

    O->>A: POST /api/aircraft + X-User-Id: 7
    A->>DB: findByOwnerId(7)
    alt no airline
        A-->>O: 404 RESOURCE_NOT_FOUND (AIRLINE_NOT_FOUND)
    else airline.status != APPROVED
        A-->>O: error AIRLINE_NOT_APPROVED
    else
        A->>DB: existsByRegistrationNumber("VT-ANA")
        A->>A: validate capacities (non-empty, no duplicate class, seatCount >= 1)
        A->>A: totalSeats = sum(capacities)
        A->>DB: INSERT aircraft + cabin capacities (one transaction, cascade)
        A-->>O: 201 AircraftResponse
    end
```

The aircraft request carries no `airlineId`; the airline is derived from the token ([§4](#4-ownership-rule)).

---

## 3. Authorization model

The gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`. `HeaderAuthenticationFilter` builds an `Authentication` with principal = user id and authority `ROLE_<role>`. `SecurityConfig` is stateless, permits `/actuator/health` and `/actuator/info`, and requires authentication elsewhere. `CurrentUser` reads id, email and role from the `SecurityContext` so services never touch `HttpServletRequest`.

| Endpoint | `@PreAuthorize` role | Service-level rule |
|---|---|---|
| `POST /api/airline` | `AIRLINE_OWNER` | Role re-checked against User Service; one airline per owner |
| `GET /api/airline/admin` | `AIRLINE_OWNER` | Resolves the caller's airline |
| `PUT /api/airline` | `AIRLINE_OWNER` | Caller's own airline only |
| `DELETE /api/airline/{id}` | `SYSTEM_ADMIN` | `requireAdmin()`; blocked if aircraft exist |
| `GET /api/airline/{id}` | any authenticated | — |
| `GET /api/airline/all` | `SYSTEM_ADMIN` | `requireAdmin()` |
| `GET /api/airline/dropdown` | any authenticated | `APPROVED` only |
| `POST /api/airline/{id}/approve\|suspend\|ban` | `SYSTEM_ADMIN` | `requireAdmin()`; legal transitions only |
| `POST /api/aircraft` | `AIRLINE_OWNER` | Caller's airline must be `APPROVED` |
| `GET /api/aircraft/all` | `AIRLINE_OWNER` | Caller's fleet only |
| `GET /api/aircraft/{id}` | any authenticated | — |
| `PUT` / `DELETE /api/aircraft/{id}` | `AIRLINE_OWNER` | Caller's own aircraft only |

Admin endpoints are checked twice: `@PreAuthorize` on the controller and `requireAdmin()` in the service. The gateway route does not restrict by role.

---

## 4. Ownership rule

> An airline owner can only read or modify resources of their own airline, and the airline is resolved from the token, never from the request.

`PUT /api/airline` has no `{id}`, `POST /api/aircraft` has no `airlineId`, and `GET /api/aircraft/all` has no filter. Each resolves the airline with:

```java
airlineRepository.findByOwnerId(currentUser.id())
        .orElseThrow(() -> new ResourceNotFoundException("AIRLINE_NOT_FOUND"));
```

Designing the id out of the URL removes the Insecure Direct Object Reference (IDOR) class of bug for these endpoints: a valid owner token cannot be used to address another owner's airline.

Where an id is required (`PUT` / `DELETE /api/aircraft/{id}`), load and ownership check are a single query:

```java
aircraftRepository.findByIdAndAirlineId(id, ownAirlineId)
        .orElseThrow(() -> new ResourceNotFoundException("AIRCRAFT_NOT_FOUND"));
```

An aircraft that exists but belongs to another airline returns the same `404` as one that does not exist, so the response does not reveal whether another owner's aircraft id is valid.

---

## 5. Airline status lifecycle

```mermaid
stateDiagram-v2
    [*] --> PENDING: create
    PENDING --> APPROVED: approve
    PENDING --> BANNED: ban
    APPROVED --> SUSPENDED: suspend
    APPROVED --> BANNED: ban
    SUSPENDED --> APPROVED: approve
    SUSPENDED --> BANNED: ban
```

| From | approve | suspend | ban |
|---|---|---|---|
| `PENDING` | -> `APPROVED` | 409 | -> `BANNED` |
| `APPROVED` | 409 | -> `SUSPENDED` | -> `BANNED` |
| `SUSPENDED` | -> `APPROVED` (reinstate) | 409 | -> `BANNED` |
| `BANNED` | 409 (terminal) | 409 | 409 |

The rules live on the enum rather than in scattered `if` checks:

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

The service performs one guard: `if (!current.canTransitionTo(target)) throw new InvalidStateTransitionException(current, target);`, which produces the message `"Cannot transition airline from BANNED to APPROVED"`.

**What status controls**

| Status | Can add aircraft | In `/dropdown` | Flight Ops accepts it for flights/schedules |
|---|---|---|---|
| `PENDING` | No | No | No |
| `APPROVED` | Yes | Yes | Yes |
| `SUSPENDED` | No | No | No |
| `BANNED` | No | No | No |

**Audit fields.** Each transition records `statusReason` (from the request), `statusChangedBy` (admin id from `X-User-Id`) and `statusChangedAt`; an approval also sets `approvedBy`.

---

## 6. Domain model and design decisions

### 6.1 Entities

Column types, lengths and constraints are listed in [§8](#8-database-design).

| Entity (table) | Key fields | JPA mapping |
|---|---|---|
| `Airline` (`airlines`) | `code` (IATA, uppercase, unique), `icaoCode` (unique, nullable), `ownerId` (unique, user id in User Service, no FK), contact fields, `status` (default `PENDING`), audit fields `statusReason`, `approvedBy`, `statusChangedBy`, `statusChangedAt` | `@OneToMany(mappedBy = "airline", cascade = ALL, orphanRemoval = true) aircrafts` |
| `Aircraft` (`aircrafts`) | `registrationNumber` (uppercase, unique), `manufacturer`, `model`, `totalSeats` (derived), `status` (`ACTIVE` / `MAINTENANCE` / `RETIRED`), `active` (soft-delete flag) | `@ManyToOne(LAZY, optional = false) airline`; `@OneToMany(mappedBy = "aircraft", cascade = ALL, orphanRemoval = true) cabinCapacities` |
| `AircraftCabinCapacity` (`aircraft_cabin_capacities`) | `cabinClass` (`ECONOMY`, `PREMIUM_ECONOMY`, `BUSINESS`, `FIRST`), `seatCount`; unique on `(aircraft_id, cabin_class)` | `@ManyToOne(LAZY, optional = false) aircraft` |

Timestamps are set by `@PrePersist` / `@PreUpdate`; enums are stored as strings. The `CabinClass` string values are a cross-service contract: Pricing, Seat and Booking services declare their own enum with the same four values.

### 6.2 Design decisions

- **Child table for capacities instead of one column per class.** Adding a cabin class needs no schema change, and "capacities for aircraft 5" (what Seat Service needs to build a seat map) is a natural query. Capacities are managed through the aggregate root (`cascade = ALL`, `orphanRemoval = true`), so an update replaces the set wholesale.
- **`totalSeats` stored although derivable.** Consumers frequently need the total without the breakdown. To prevent drift it is never accepted from the client; the service recomputes it on every create and update in the same transaction as the capacities.
- **`ownerId` without a foreign key.** Users live in `airlinq_user_db`, owned by User Service; database-per-service rules out a cross-database FK. Consistency is checked at write time through the Feign call. The one-airline-per-owner rule is local and enforced by `uk_airlines_owner_id`.
- **Local copy of `UserResponse`.** `client/dto/UserResponse` is this service's own class with `@JsonIgnoreProperties(ignoreUnknown = true)`, not a shared jar, so User Service can add fields and deploy independently.

---

## 7. Low Level Design (LLD)

### 7.1 Package structure

```
airline-service/src/main/java/com/airlinq/airlineservice/
├── AirlineServiceApplication.java
├── client/       UserClient (@FeignClient "user-service"), dto/UserResponse
├── config/       SecurityConfig, HeaderAuthenticationFilter,
│                 FeignConfig (registers UserServiceErrorDecoder),
│                 FeignRequestInterceptor (propagates X-User-*),
│                 UserServiceErrorDecoder,
│                 UserLookupService (@CircuitBreaker + @TimeLimiter around UserClient)
├── controller/   AirlineController (/api/airline), AircraftController (/api/aircraft)
├── service/      AirlineService, AircraftService, impl/AirlineServiceImpl, impl/AircraftServiceImpl
├── repository/   AirlineRepository, AircraftRepository, AircraftCabinCapacityRepository
├── entity/       Airline, Aircraft, AircraftCabinCapacity
├── enums/        AirlineStatus (canTransitionTo), AircraftStatus, CabinClass
├── dto/request/  CreateAirlineRequest, UpdateAirlineRequest, StatusUpdateRequest,
│                 CreateAircraftRequest, UpdateAircraftRequest, AircraftCapacityItemRequest
├── dto/response/ AirlineResponse, AirlineSummaryResponse, AircraftResponse,
│                 AircraftCapacityResponse, ApiError
├── util/         CurrentUser
└── exception/    ResourceNotFoundException, DuplicateResourceException, AccessDeniedException,
                  InvalidStateTransitionException, RemoteServiceException, GlobalExceptionHandler
```

### 7.2 Transactions

Write methods (`create`, `update`, `delete`, status transitions) are `@Transactional` at method level. Aircraft and its capacities are saved through one cascade, so they commit or roll back together; a failed capacity insert cannot leave a zero-seat aircraft.

---

## 8. Database design

Schema is generated by Hibernate (`ddl-auto: update`) from the entities.

```sql
CREATE TABLE airlines (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    name              VARCHAR(150)  NOT NULL,
    code              VARCHAR(20)   NOT NULL,
    icao_code         VARCHAR(4),
    owner_id          BIGINT        NOT NULL,
    logo_url          VARCHAR(500),
    contact_email     VARCHAR(150),
    contact_phone     VARCHAR(30),
    country_code      VARCHAR(10),
    description       VARCHAR(2000),
    status            VARCHAR(30)   NOT NULL,
    status_reason     VARCHAR(500),
    approved_by       BIGINT,
    status_changed_by BIGINT,
    status_changed_at DATETIME,
    created_at        DATETIME      NOT NULL,
    updated_at        DATETIME      NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_airlines_code (code),
    UNIQUE KEY uk_airlines_icao_code (icao_code),
    UNIQUE KEY uk_airlines_owner_id (owner_id),
    KEY idx_airlines_owner_id (owner_id),
    KEY idx_airlines_status (status)
);

CREATE TABLE aircrafts (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    airline_id          BIGINT       NOT NULL,
    registration_number VARCHAR(50)  NOT NULL,
    manufacturer        VARCHAR(100) NOT NULL,
    model               VARCHAR(100) NOT NULL,
    total_seats         INT          NOT NULL,
    status              VARCHAR(30)  NOT NULL,
    active              BOOLEAN      NOT NULL,
    created_at          DATETIME     NOT NULL,
    updated_at          DATETIME     NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_aircrafts_registration_number (registration_number),
    KEY idx_aircrafts_airline_id (airline_id),
    KEY idx_aircrafts_status (status),
    FOREIGN KEY (airline_id) REFERENCES airlines (id)
);

CREATE TABLE aircraft_cabin_capacities (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    aircraft_id BIGINT      NOT NULL,
    cabin_class VARCHAR(30) NOT NULL,
    seat_count  INT         NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_aircraft_cabin_capacity (aircraft_id, cabin_class),
    KEY idx_aircraft_cabin_capacity_aircraft (aircraft_id),
    KEY idx_aircraft_cabin_capacity_class (cabin_class),
    FOREIGN KEY (aircraft_id) REFERENCES aircrafts (id)
);
```

- `uk_airlines_owner_id` enforces one airline per owner at the database level. `existsByOwnerId` gives the friendly error; the constraint holds under a concurrent double submit (surfacing as `409 CONSTRAINT_VIOLATION`).
- `uk_aircraft_cabin_capacity` prevents two rows for the same class on one aircraft, which would double-count seats.
- Child-row deletion is handled by JPA (`cascade = ALL`, `orphanRemoval = true`), not by `ON DELETE CASCADE` in the schema.

---

## 9. Calling User Service (Feign + Resilience4j)

### 9.1 Client

```java
@FeignClient(name = "user-service")
public interface UserClient {
    @GetMapping("/api/users/{id}")
    UserResponse getUserById(@PathVariable("id") Long id);
}
```

`user-service` is resolved through Eureka; no URL is hardcoded.

### 9.2 Header propagation

Feign does not forward incoming headers on its own. Without them, User Service's `HeaderAuthenticationFilter` finds no identity and rejects the call. `FeignRequestInterceptor` copies `X-User-Id`, `X-User-Email` and `X-User-Role` from the current request onto every outbound Feign request, and returns early when there is no request context (scheduled or async work).

Because the call runs on a different thread (see 9.4), `UserLookupService` captures the caller's `RequestAttributes` and sets them on the async thread before invoking the client, then resets them in `finally`. This is what lets the interceptor see the headers.

### 9.3 Error decoding

`UserServiceErrorDecoder` (registered in `FeignConfig`) maps non-2xx responses:

| User Service status | Decoded exception |
|---|---|
| 400 | `IllegalArgumentException` |
| 401, 403 | `IllegalStateException("User service access denied")` |
| 404 | `ResourceNotFoundException("OWNER_NOT_FOUND")` |
| 500, 502, 503, 504 | `IllegalStateException("USER_SERVICE_UNAVAILABLE")` |
| other | `IllegalStateException("REMOTE_ERROR")` |

`AirlineServiceImpl.assertAirlineOwner` treats any failure of the lookup other than a failed role check as `RemoteServiceException("USER_SERVICE_UNAVAILABLE")`, returned as `503`. A `503` tells the client the request was valid and a dependency is down, which is different from a `500` bug.

### 9.4 Circuit breaker and timeouts

`UserLookupService.getUserById` is annotated `@CircuitBreaker(name = "userService", fallbackMethod = "fallbackUserLookup")` and `@TimeLimiter(name = "userService")`, and returns a `CompletableFuture`.

| Setting (`resilience4j.properties`) | Value |
|---|---|
| Sliding window size | 10 calls |
| Minimum calls before evaluating | 5 |
| Failure-rate threshold | 50% |
| Wait in open state | 5 s, then automatic half-open |
| Calls permitted in half-open | 3 |
| Time limiter timeout | 2 s (cancel after 1 s) |
| Circuit breaker health indicator | registered |

Feign client timeouts (`application.yml`, all clients): `connectTimeout: 3000`, `readTimeout: 5000`. The 2-second time limiter fires first, so a hung User Service costs at most ~2 s per request, and once the failure rate crosses the threshold the circuit opens and calls fail fast through the fallback (`OWNER_NOT_FOUND` for a 404, otherwise `USER_SERVICE_UNAVAILABLE`).

---

## 10. API contract

Base URL through the gateway: `http://localhost:8080`. The gateway route `airline-service` matches `/api/airline/**` and `/api/aircraft/**` and forwards to `lb://airline-service`.

### 10.1 Airline endpoints

| Method | Endpoint | Role | Request | Response |
|---|---|---|---|---|
| `POST` | `/api/airline` | AIRLINE_OWNER | `CreateAirlineRequest` | `201` `AirlineResponse` |
| `GET` | `/api/airline/admin` | AIRLINE_OWNER | — | `AirlineResponse` (caller's airline; `404` if none) |
| `GET` | `/api/airline/{id}` | any | — | `AirlineResponse` |
| `GET` | `/api/airline/all` | SYSTEM_ADMIN | — | `List<AirlineSummaryResponse>` (all statuses) |
| `GET` | `/api/airline/dropdown` | any | — | `List<AirlineSummaryResponse>` (`APPROVED` only) |
| `PUT` | `/api/airline` | AIRLINE_OWNER | `UpdateAirlineRequest` | `AirlineResponse` |
| `DELETE` | `/api/airline/{id}` | SYSTEM_ADMIN | — | `204`; `409` if the airline has any aircraft |
| `POST` | `/api/airline/{id}/approve` | SYSTEM_ADMIN | `StatusUpdateRequest` | `AirlineResponse` |
| `POST` | `/api/airline/{id}/suspend` | SYSTEM_ADMIN | `StatusUpdateRequest` | `AirlineResponse` |
| `POST` | `/api/airline/{id}/ban` | SYSTEM_ADMIN | `StatusUpdateRequest` | `AirlineResponse` |

**`CreateAirlineRequest`**

```json
{
  "name": "IndiGo", "code": "6E", "icaoCode": "IGO",
  "contactEmail": "support@indigo.example", "contactPhone": "9876543210", "countryCode": "IN",
  "logoUrl": "https://cdn.example.com/6e.png", "description": "Low-cost carrier"
}
```

| Field | Rules |
|---|---|
| `name` | `@NotBlank` |
| `code` | `@NotBlank`, `^[A-Za-z0-9]{2}$` (airline codes can contain a digit, e.g. `6E`) |
| `icaoCode` | optional, `^[A-Za-z]{3}$` |
| `contactEmail` | `@NotBlank`, `@Email` |
| `contactPhone` | `@NotBlank` |
| `countryCode` | `@NotBlank`, `^[A-Za-z]{2}$` |
| `logoUrl`, `description` | optional |

The request has no `ownerId` (taken from the token) and no `status` (always `PENDING`).

**`UpdateAirlineRequest`**: `name` (`@NotBlank`), `contactEmail` (`@Email`), `countryCode` (`^[A-Za-z]{2}$`, kept if null), `contactPhone`, `logoUrl`, `description`. `code`, `icaoCode`, `ownerId` and `status` are immutable through this endpoint; status changes only through the admin transition endpoints.

**`StatusUpdateRequest`**: `{ "reason": "Documents verified" }`. `reason` is `@NotBlank`, so it is required for all three transitions. Approve, suspend and ban are separate endpoints rather than one `PATCH /status`, so the URL documents the available actions.

**`AirlineResponse`**: `id, name, code, icaoCode, ownerId, logoUrl, contactEmail, contactPhone, countryCode, description, status, statusReason, approvedBy, statusChangedBy, statusChangedAt, aircraftCount, createdAt, updatedAt`.

**`AirlineSummaryResponse`**: `id, name, code, icaoCode, logoUrl, status, ownerId, aircraftCount, createdAt`.

### 10.2 Aircraft endpoints

| Method | Endpoint | Role | Request | Response |
|---|---|---|---|---|
| `POST` | `/api/aircraft` | AIRLINE_OWNER | `CreateAircraftRequest` | `201` `AircraftResponse` |
| `GET` | `/api/aircraft/{id}` | any | — | `AircraftResponse` |
| `GET` | `/api/aircraft/all` | AIRLINE_OWNER | — | `List<AircraftResponse>` (caller's fleet, including inactive) |
| `PUT` | `/api/aircraft/{id}` | AIRLINE_OWNER | `UpdateAircraftRequest` | `AircraftResponse` |
| `DELETE` | `/api/aircraft/{id}` | AIRLINE_OWNER | — | `204` (soft delete: `active = false`) |

**`CreateAircraftRequest`**

```json
{
  "registrationNumber": "VT-ANA", "manufacturer": "Airbus", "model": "A320neo", "status": "ACTIVE",
  "capacities": [ { "cabinClass": "ECONOMY", "seatCount": 168 }, { "cabinClass": "BUSINESS", "seatCount": 12 } ]
}
```

| Field | Rules |
|---|---|
| `registrationNumber` | `@NotBlank`, `^[A-Z0-9-]{4,10}$`, unique |
| `manufacturer`, `model` | `@NotBlank` |
| `status` | optional, defaults to `ACTIVE` |
| `capacities` | `@NotEmpty`, `@Valid` |
| `capacities[].cabinClass` | `@NotNull`, valid enum value |
| `capacities[].seatCount` | `@NotNull`, `@Min(1)` |

The service additionally rejects a duplicate `cabinClass` in the list (`DUPLICATE_CABIN_CLASS`) and computes `totalSeats` itself.

**`UpdateAircraftRequest`**: `manufacturer`, `model` (`@NotBlank`), optional `status`, and `capacities` (same rules). `registrationNumber` cannot be changed. The capacity set is replaced wholesale and `totalSeats` recomputed.

**`AircraftResponse`**

```json
{
  "id": 1, "registrationNumber": "VT-ANA", "manufacturer": "Airbus", "model": "A320neo",
  "totalSeats": 180, "status": "ACTIVE", "active": true,
  "airline": { "id": 1, "name": "IndiGo", "code": "6E", "logoUrl": "...", "status": "APPROVED", "createdAt": "..." },
  "capacities": [ { "cabinClass": "ECONOMY", "seatCount": 168 }, { "cabinClass": "BUSINESS", "seatCount": 12 } ],
  "createdAt": "2026-09-20T12:10:00", "updatedAt": "2026-09-20T12:10:00"
}
```

The nested airline summary and capacities let a consumer verify ownership and read seat counts in one call.

---

## 11. API consumed by other services

Flight Ops, Pricing and Seat each declare their own `AirlineClient` (`@FeignClient(name = "airline-service")`) with local DTO copies, and propagate `X-User-*` headers so the owner-scoped endpoints resolve the same caller:

```java
@GetMapping("/api/airline/admin")
AirlineResponse getOwnAirline();

@GetMapping("/api/aircraft/{id}")
AircraftResponse getAircraftById(@PathVariable("id") Long id);
```

(Flight Ops' client also declares `GET /api/airline/{id}`.)

| Consumer | Uses |
|---|---|
| Flight Ops | `status == APPROVED` on the caller's airline; `aircraft.airline.id` equals the caller's airline id |
| Pricing | Caller's airline id for fare ownership; `aircraft.capacities` contains the fare's cabin class |
| Seat | Caller's airline id; `aircraft.airline.id` for ownership; `aircraft.capacities` to generate seat maps |

The nested `airline.id` on `AircraftResponse` is what lets a consumer verify that an aircraft belongs to the caller's airline in a single call, preventing an owner from attaching a competitor's aircraft to a flight, fare or seat map. JSON field names on these responses are the contract and are kept stable.

---

## 12. Error handling

All errors handled by `GlobalExceptionHandler` use the `ApiError` envelope: `timestamp, status, error, code, message, path, fieldErrors`.

| Exception | Status | `code` | Typical `message` |
|---|---|---|---|
| `MethodArgumentNotValidException` | 400 | `VALIDATION_FAILED` | with `fieldErrors` |
| `ConstraintViolationException` | 400 | `VALIDATION_FAILED` | |
| `AccessDeniedException` (service) | 403 | `ACCESS_DENIED` | fixed text (covers `USER_NOT_AIRLINE_OWNER`, `requireAdmin()`) |
| `ResourceNotFoundException` | 404 | `RESOURCE_NOT_FOUND` | `AIRLINE_NOT_FOUND` / `AIRCRAFT_NOT_FOUND` |
| `DuplicateResourceException` | 409 | `DUPLICATE_RESOURCE` | `AIRLINE_ALREADY_EXISTS_FOR_OWNER` / `AIRLINE_CODE_EXISTS` / `REGISTRATION_NUMBER_EXISTS` / `AIRLINE_HAS_AIRCRAFT` |
| `InvalidStateTransitionException` | 409 | `INVALID_STATUS_TRANSITION` | `Cannot transition airline from X to Y` |
| `RemoteServiceException` | 503 | `USER_SERVICE_UNAVAILABLE` | `A required service is unavailable. Please retry.` |
| `DataIntegrityViolationException` | 409 | `CONSTRAINT_VIOLATION` | |

`@PreAuthorize` denials are handled by Spring Security and return `403`.

Two service-level checks throw JDK exceptions that `GlobalExceptionHandler` does not map, so they surface through Spring's default error handling rather than the `ApiError` envelope: `IllegalStateException("AIRLINE_NOT_APPROVED")` when adding aircraft to a non-approved airline, and `IllegalArgumentException("DUPLICATE_CABIN_CLASS")` for a repeated cabin class.

---

## 13. Configuration

```yaml
server:
  port: 5002
spring:
  application:
    name: airline-service
  datasource:
    url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_airline_db}?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
  jpa:
    hibernate:
      ddl-auto: update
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
management:
  endpoints:
    web:
      exposure:
        include: health,info
```

- Resilience4j settings for the `userService` instance are in `src/main/resources/resilience4j.properties` ([§9.4](#94-circuit-breaker-and-timeouts)).
- No JWT secret: the service trusts gateway-forwarded headers and never verifies tokens.
- Under Docker Compose, the service uses its own database (`airlinq_airline_db`) on the shared `mysql` container, registers in Eureka by container hostname (`EUREKA_INSTANCE_HOSTNAME=airline-service`, `EUREKA_INSTANCE_PREFERIPADDRESS=false`), and its healthcheck polls `/actuator/health` on port 5002. Compose `depends_on` waits for MySQL and Eureka to be healthy, not for User Service; an unavailable User Service is handled at runtime by the time limiter, circuit breaker and `503` response.
