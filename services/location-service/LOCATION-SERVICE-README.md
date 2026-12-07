# AirLinq — Location Service (Cities & Airports)

> Port: **5004** · Database: **airlinq_location_db** · Registers with: **Eureka (8761)** · Exposed publicly only through: **API Gateway (8080)**
>
> Build this **after** User Service, **before** Airline Service.

This is your reference-data service. It has no upstream dependencies — it calls nothing — which makes it the right place to practise the CRUD + validation + search + Feign-provider pattern before you write your first Feign *consumer* in Airline Service.

---

## Table of Contents

1. [Scope — what this service owns](#1-scope--what-this-service-owns)
2. [Why this service is different from User Service](#2-why-this-service-is-different-from-user-service)
3. [High Level Design (HLD)](#3-high-level-design-hld)
4. [Authorization model](#4-authorization-model)
5. [Domain model & the decisions inside it](#5-domain-model--the-decisions-inside-it)
6. [Low Level Design (LLD)](#6-low-level-design-lld)
7. [Database design](#7-database-design)
8. [API contract](#8-api-contract)
9. [Search & pagination](#9-search--pagination)
10. [Delete semantics & cross-service referential integrity](#10-delete-semantics--cross-service-referential-integrity)
11. [Caching](#11-caching)
12. [The Feign contract you are publishing](#12-the-feign-contract-you-are-publishing)
13. [Error handling](#13-error-handling)
14. [Configuration & Docker](#14-configuration--docker)
15. [Implementation order (build checklist)](#15-implementation-order-build-checklist)
16. [Testing plan](#16-testing-plan)
17. [Common mistakes to avoid](#17-common-mistakes-to-avoid)
18. [What "done" looks like](#18-what-done-looks-like)

---

## 1. Scope — what this service owns

Location Service is the single source of truth for **where flights can go**.

**In scope**

| Capability | Notes |
|---|---|
| City CRUD | Admin-managed master data |
| City search | By name fragment, country code, active status |
| City existence check | `GET /api/cities/exists/{cityCode}` — cheap boolean for clients |
| Airport CRUD | Each airport belongs to exactly one city |
| Airports by city | Powers "flying from Mumbai" → BOM + any secondary airports |
| Dropdown/lookup feeds | Active-only lists for the booking UI |

**Out of scope**

- Flights, routes, schedules — Flight Ops Service.
- Distance or duration calculation between airports. Store coordinates so it's *possible* later, but don't build a haversine endpoint now.
- Terminal-level gate data.

**Consumers of this service**

| Consumer | Why it calls |
|---|---|
| Flight Ops Service (5005) | Validate `originAirportId` / `destinationAirportId` when a flight is created; enrich flight responses with airport name + city |
| Client / frontend | City and airport dropdowns on the search form |

Flight Ops is the important one. Everything in the API you design here should be shaped by the question: *what does Flight Ops need, and can it get it in one call?*

---

## 2. Why this service is different from User Service

Worth being explicit, because the differences drive most of the design decisions below.

| | User Service | Location Service |
|---|---|---|
| Data volatility | Rows change constantly | Near-static reference data |
| Who writes | Anyone (signup) | `SYSTEM_ADMIN` only |
| Who reads | The owner, admins | Everyone, constantly |
| Entity count | 1 | 2, with a relationship |
| Feign role | Provider (Airline calls it) | Provider (Flight Ops calls it) |
| Caching | Pointless / harmful | Genuinely useful |
| Deletes | Soft (bookings reference users) | Soft, *and* guarded by children |

The two new things you'll learn here: **a JPA relationship done correctly**, and **dynamic search with pagination**. Both recur in almost every later service.

---

## 3. High Level Design (HLD)

### 3.1 Position in the platform

```
        Client (search form)
               |
               v
        API Gateway :8080
               |
      +--------+---------+
      |                  |
      v                  v
 User Service      Location Service :5004
   :5001                  ^
                          |  Feign: validate + enrich airports
                          |
                 Flight Ops Service :5005
                          |
                          v
                   (Pricing, Seat, Booking...)

 Location Service -> MySQL: airlinq_location_db
 Location Service calls NOTHING. It is a leaf provider.
```

### 3.2 Create-airport flow (the one with a real business rule)

```mermaid
sequenceDiagram
    participant A as Admin
    participant G as API Gateway
    participant L as Location Service
    participant DB as MySQL

    A->>G: POST /api/airport (Bearer admin token)
    G->>G: verify JWT, check role == SYSTEM_ADMIN
    G->>L: forward + X-User-Id/Email/Role
    L->>L: @Valid on CreateAirportRequest
    L->>DB: findById(cityId)
    alt city missing
        L-->>A: 404 CITY_NOT_FOUND
    else city inactive
        L-->>A: 409 CITY_NOT_ACTIVE
    else
        L->>DB: existsByIataCode(code)
        alt duplicate
            L-->>A: 409 AIRPORT_CODE_EXISTS
        else
            L->>L: default timezone from city if null
            L->>DB: INSERT airport
            L-->>A: 201 AirportResponse (with nested city summary)
        end
    end
```

### 3.3 Flight Ops consuming this service

```mermaid
sequenceDiagram
    participant FO as Flight Ops Service
    participant E as Eureka
    participant L as Location Service

    FO->>E: resolve "location-service"
    E-->>FO: instance address
    FO->>L: GET /api/airport/12
    L-->>FO: {id, iataCode, name, timezone, city:{...}}
    FO->>FO: reject flight if origin == destination,<br/>or either airport inactive
```

Note what Flight Ops does **not** do: it doesn't store the airport name on the flight row and it doesn't query `airlinq_location_db`. It stores `airportId` and asks.

---

## 4. Authorization model

Same mechanism as User Service — the gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`; a `HeaderAuthenticationFilter` turns those into an `Authentication`. Copy both classes over unchanged.

| Endpoint group | Role required |
|---|---|
| All `GET` on cities and airports | Any authenticated user |
| `POST` / `PUT` / `DELETE` on cities | `SYSTEM_ADMIN` |
| `POST` / `PUT` / `DELETE` on airports | `SYSTEM_ADMIN` |

Enforce it **twice**: at the gateway route level, and with `@PreAuthorize("hasRole('SYSTEM_ADMIN')")` on the controller method. That isn't redundancy for its own sake — the gateway rule protects the public edge, the annotation protects against a misconfigured route or a future internal caller.

Reference data is one of the few places where "any authenticated user can read" is correct. Airport lists aren't secret; they're on every airline's website.

---

## 5. Domain model & the decisions inside it

### 5.1 City

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `name` | String(100) | "Mumbai" |
| `cityCode` | String(3) | IATA **metro** code, e.g. `BOM`, `NYC`, `LON`. Unique, uppercase |
| `countryName` | String(100) | "India" |
| `countryCode` | String(2) | ISO 3166-1 alpha-2, e.g. `IN`. Uppercase |
| `stateOrRegion` | String(100) | Nullable |
| `timezone` | String(50) | IANA zone id, e.g. `Asia/Kolkata` |
| `latitude` / `longitude` | Double | Nullable, for future distance work |
| `active` | boolean | Soft-delete / hide flag |
| `createdAt` / `updatedAt` | LocalDateTime | Auditing |

### 5.2 Airport

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK |
| `name` | String(150) | "Chhatrapati Shivaji Maharaj International Airport" |
| `iataCode` | String(3) | Unique, uppercase, e.g. `BOM` |
| `icaoCode` | String(4) | Unique **when present**, nullable, e.g. `VABB` |
| `city` | City | `@ManyToOne`, `FetchType.LAZY`, `nullable = false` |
| `timezone` | String(50) | IANA zone id |
| `latitude` / `longitude` | Double | Nullable |
| `terminalCount` | Integer | Nullable, cosmetic |
| `active` | boolean | |
| `createdAt` / `updatedAt` | LocalDateTime | |

### 5.3 Four decisions worth understanding

**Why a separate city metro code and airport IATA code, when they're often identical?**
Because sometimes they aren't. London's metro code is `LON`, but its airports are `LHR`, `LGW`, `STN`, `LTN`. New York is `NYC` with `JFK`, `LGA`, `EWR`. If you collapse them you can never support "search all London airports", which is a feature every real booking site has. For Mumbai they happen to both be `BOM` — that's a coincidence, not a rule.

**Why does `timezone` live on the airport and not only the city?**
This is the field that matters most to the rest of AirLinq and the easiest to leave out. A flight departs at 09:30 **local time at the origin** and arrives 11:45 **local time at the destination** — and those are different zones. Without a per-airport IANA zone id, Flight Ops cannot correctly convert a schedule into a UTC instant, and your flight durations will be wrong by hours for any international route. Store the IANA id (`Asia/Kolkata`), never an offset like `+05:30`, because offsets change with daylight saving.

Default it from the city when the admin doesn't supply one — an airport is essentially always in its city's zone — but keep the column so the rare exception is representable.

**Why is the relationship unidirectional (`Airport → City`) and not bidirectional?**
A `@OneToMany` list of airports on `City` buys you `city.getAirports()` and costs you: accidental N+1 queries, lazy-initialisation exceptions during JSON serialisation, and cascade behaviour that will eventually delete something you didn't mean to. You need "airports in a city" exactly once, and `airportRepository.findByCityId(id)` gives you that with a plain indexed query. Keep the owning side only.

**Why `active` instead of deleting rows?**
Covered in section 10 — short version: Flight Ops stores `airportId`, and a hard delete leaves it pointing at nothing.

---

## 6. Low Level Design (LLD)

### 6.1 Package structure

```
location-service/
├── Dockerfile
├── pom.xml
└── src/main/java/com/airlinq/locationservice/
    ├── LocationServiceApplication.java
    │
    ├── config/
    │   ├── SecurityConfig.java              // copied from user-service
    │   ├── HeaderAuthenticationFilter.java  // copied from user-service
    │   └── CacheConfig.java                 // Caffeine / simple cache
    │
    ├── controller/
    │   ├── CityController.java              // /api/cities/**
    │   └── AirportController.java           // /api/airport/**
    │
    ├── service/
    │   ├── CityService.java
    │   ├── AirportService.java
    │   └── impl/
    │       ├── CityServiceImpl.java
    │       └── AirportServiceImpl.java
    │
    ├── repository/
    │   ├── CityRepository.java
    │   ├── AirportRepository.java
    │   └── specification/
    │       └── CitySpecification.java       // dynamic search
    │
    ├── entity/
    │   ├── City.java
    │   ├── Airport.java
    │   └── Auditable.java                   // @MappedSuperclass for timestamps
    │
    ├── dto/
    │   ├── request/
    │   │   ├── CreateCityRequest.java
    │   │   ├── UpdateCityRequest.java
    │   │   ├── CreateAirportRequest.java
    │   │   └── UpdateAirportRequest.java
    │   └── response/
    │       ├── CityResponse.java
    │       ├── CitySummaryResponse.java     // nested inside AirportResponse
    │       ├── AirportResponse.java
    │       ├── PageResponse.java            // generic pagination envelope
    │       └── ApiError.java
    │
    ├── mapper/
    │   ├── CityMapper.java
    │   └── AirportMapper.java
    │
    └── exception/
        ├── ResourceNotFoundException.java
        ├── DuplicateResourceException.java
        ├── ResourceInUseException.java       // NEW: city has airports
        ├── InvalidStateException.java        // NEW: city inactive
        └── GlobalExceptionHandler.java
```

**A note on the copied classes.** `SecurityConfig`, `HeaderAuthenticationFilter`, `ApiError`, `GlobalExceptionHandler`, and the base exceptions are now duplicated across two services and will be duplicated across nine. You have two options:

- **Copy-paste into each service.** Every service stays independently deployable, which is the microservice orthodoxy. Cost: nine copies to fix when you change one.
- **Extract an `airlinq-common` Maven module** that each service depends on. Much less duplication, and since you already have a Maven multi-module build it's cheap.

For a project of this size I'd extract the module, but keep only genuinely cross-cutting things in it — security plumbing, error envelope, base exceptions. The moment you're tempted to put a *domain* class in there, stop; shared domain models are how a microservice project quietly turns back into a monolith.

Decide now, before there are five copies.

### 6.2 Repositories

```java
public interface CityRepository
        extends JpaRepository<City, Long>, JpaSpecificationExecutor<City> {

    Optional<City> findByCityCode(String cityCode);
    boolean existsByCityCode(String cityCode);
    boolean existsByCityCodeAndIdNot(String cityCode, Long id);   // for update
    Page<City> findByCountryCodeIgnoreCase(String countryCode, Pageable pageable);
    List<City> findByActiveTrue();
}

public interface AirportRepository extends JpaRepository<Airport, Long> {

    Optional<Airport> findByIataCode(String iataCode);
    boolean existsByIataCode(String iataCode);
    boolean existsByIataCodeAndIdNot(String iataCode, Long id);
    List<Airport> findByCityId(Long cityId);
    List<Airport> findByCityIdAndActiveTrue(Long cityId);
    boolean existsByCityId(Long cityId);                          // delete guard
    long countByCityId(Long cityId);
}
```

`existsByXAndIdNot` is the method people forget. On update, a plain `existsByIataCode` returns `true` for the row you're editing, so saving an airport without changing its code throws a spurious 409.

### 6.3 Service-layer rules

**`CityServiceImpl.create`**
1. Normalise: `cityCode.trim().toUpperCase()`, `countryCode.trim().toUpperCase()`.
2. `existsByCityCode` → `DuplicateResourceException`.
3. Validate `timezone` is a real IANA id (section 17, mistake #3).
4. Save with `active = true`.

**`CityServiceImpl.update`** — load or 404, `existsByCityCodeAndIdNot` → 409, apply changes, save. Don't let `id` or `createdAt` be overwritten from the request DTO.

**`CityServiceImpl.delete`** — see section 10.

**`AirportServiceImpl.create`**
1. Normalise codes to uppercase.
2. Load the city or throw `ResourceNotFoundException("CITY_NOT_FOUND")`.
3. If the city is inactive → `InvalidStateException("CITY_NOT_ACTIVE")`. You don't want airports attached to a city that's been retired.
4. `existsByIataCode` → 409. Same for `icaoCode` if provided.
5. If `timezone` is null, inherit `city.getTimezone()`.
6. Save, map to `AirportResponse` with nested `CitySummaryResponse`.

Keep all of this in the service. The controller should be four lines.

---

## 7. Database design

```sql
CREATE TABLE cities (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    name            VARCHAR(100) NOT NULL,
    city_code       VARCHAR(3)   NOT NULL,
    country_name    VARCHAR(100) NOT NULL,
    country_code    VARCHAR(2)   NOT NULL,
    state_or_region VARCHAR(100),
    timezone        VARCHAR(50)  NOT NULL,
    latitude        DOUBLE,
    longitude       DOUBLE,
    active          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      DATETIME     NOT NULL,
    updated_at      DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_cities_city_code (city_code),
    KEY idx_cities_country_code (country_code),
    KEY idx_cities_name (name)
);

CREATE TABLE airports (
    id             BIGINT       NOT NULL AUTO_INCREMENT,
    name           VARCHAR(150) NOT NULL,
    iata_code      VARCHAR(3)   NOT NULL,
    icao_code      VARCHAR(4),
    city_id        BIGINT       NOT NULL,
    timezone       VARCHAR(50)  NOT NULL,
    latitude       DOUBLE,
    longitude      DOUBLE,
    terminal_count INT,
    active         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at     DATETIME     NOT NULL,
    updated_at     DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_airports_iata (iata_code),
    UNIQUE KEY uk_airports_icao (icao_code),
    KEY idx_airports_city (city_id),
    CONSTRAINT fk_airports_city FOREIGN KEY (city_id) REFERENCES cities (id)
);
```

Notes:

- `idx_airports_city` matters. `findByCityId` runs on every flight search; without the index it's a full scan.
- `UNIQUE` on a nullable column in MySQL permits multiple `NULL`s, which is exactly the behaviour you want for `icao_code` — many small airports don't have one.
- The FK lives **inside** this database. That's fine and correct: it's within one service's boundary. What you must never add is an FK from another service's database to `cities`.
- `idx_cities_name` helps the `LIKE 'mum%'` search. It won't help `LIKE '%mum%'` — leading wildcards can't use a B-tree index. Acceptable at this data volume; the real fix is full-text search, which is out of scope.

---

## 8. API contract

Base URL through the gateway: `http://localhost:8080`

### 8.1 City endpoints

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/cities` | ADMIN | Create city |
| `GET` | `/api/cities/{id}` | any | Get by id |
| `GET` | `/api/cities/all` | any | List (paginated) |
| `GET` | `/api/cities/search` | any | Filtered search |
| `GET` | `/api/cities/country/{countryCode}` | any | Cities in a country |
| `GET` | `/api/cities/exists/{cityCode}` | any | Boolean check |
| `PUT` | `/api/cities/{id}` | ADMIN | Update |
| `DELETE` | `/api/cities/{id}` | ADMIN | Soft delete |

**`POST /api/cities`** request
```json
{
  "name": "Mumbai",
  "cityCode": "BOM",
  "countryName": "India",
  "countryCode": "IN",
  "stateOrRegion": "Maharashtra",
  "timezone": "Asia/Kolkata",
  "latitude": 19.0760,
  "longitude": 72.8777
}
```

Validation:

| Field | Rules |
|---|---|
| `name` | `@NotBlank`, 2–100 |
| `cityCode` | `@NotBlank`, `@Pattern("^[A-Za-z]{3}$")` |
| `countryName` | `@NotBlank`, max 100 |
| `countryCode` | `@NotBlank`, `@Pattern("^[A-Za-z]{2}$")` |
| `timezone` | `@NotBlank`, must be a valid IANA zone |
| `latitude` | `@DecimalMin("-90")`, `@DecimalMax("90")` |
| `longitude` | `@DecimalMin("-180")`, `@DecimalMax("180")` |

Response `201`
```json
{
  "id": 1,
  "name": "Mumbai",
  "cityCode": "BOM",
  "countryName": "India",
  "countryCode": "IN",
  "stateOrRegion": "Maharashtra",
  "timezone": "Asia/Kolkata",
  "latitude": 19.076,
  "longitude": 72.8777,
  "active": true,
  "airportCount": 0,
  "createdAt": "2026-09-20T11:04:22"
}
```

`airportCount` is a small nicety that saves the admin UI a second call. Populate it with `countByCityId` — but only on the single-city response, never inside a list, or you've written an N+1.

**`GET /api/cities/exists/{cityCode}`** returns
```json
{ "cityCode": "BOM", "exists": true }
```
Return `200` with `exists: false` rather than `404`. This endpoint answers a question; "no" is a successful answer. Reserve `404` for "the resource you named doesn't exist", which is a different situation.

### 8.2 Airport endpoints

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/airport` | ADMIN | Create airport |
| `GET` | `/api/airport/{id}` | any | Get by id |
| `GET` | `/api/airport/all` | any | List (paginated) |
| `GET` | `/api/airport/cityId/{cityId}` | any | Airports in a city |
| `PUT` | `/api/airport/{id}` | ADMIN | Update |
| `DELETE` | `/api/airport/{id}` | ADMIN | Soft delete |

**`POST /api/airport`** request
```json
{
  "name": "Chhatrapati Shivaji Maharaj International Airport",
  "iataCode": "BOM",
  "icaoCode": "VABB",
  "cityId": 1,
  "timezone": "Asia/Kolkata",
  "latitude": 19.0896,
  "longitude": 72.8656,
  "terminalCount": 2
}
```

Response `201`
```json
{
  "id": 1,
  "name": "Chhatrapati Shivaji Maharaj International Airport",
  "iataCode": "BOM",
  "icaoCode": "VABB",
  "timezone": "Asia/Kolkata",
  "latitude": 19.0896,
  "longitude": 72.8656,
  "terminalCount": 2,
  "active": true,
  "city": {
    "id": 1,
    "name": "Mumbai",
    "cityCode": "BOM",
    "countryName": "India",
    "countryCode": "IN"
  },
  "createdAt": "2026-09-20T11:06:10"
}
```

**Nest the city summary; never return a bare `cityId`.** Flight Ops needs to display "Mumbai (BOM)" next to every flight. If your response only carries `cityId`, Flight Ops has to make a second call per airport, per flight, on every search — which is the classic microservices performance trap. One flat response with the four fields that matter removes an entire round trip.

Equally: don't nest the *full* city with its own airport list. `CitySummaryResponse` is deliberately a different, smaller class than `CityResponse`.

### 8.3 Gateway routes to add

| Path | Auth | Roles |
|---|---|---|
| `/api/cities/**` `GET` | JWT | any |
| `/api/cities/**` `POST,PUT,DELETE` | JWT | `SYSTEM_ADMIN` |
| `/api/airport/**` `GET` | JWT | any |
| `/api/airport/**` `POST,PUT,DELETE` | JWT | `SYSTEM_ADMIN` |

---

## 9. Search & pagination

`GET /api/cities/search?q=mum&countryCode=IN&active=true&page=0&size=20&sort=name,asc`

All filters optional and combinable. Two ways to build this:

**Option A — `@Query` with null checks** (simpler, fine for 3 filters)
```java
@Query("""
    SELECT c FROM City c
    WHERE (:q IS NULL OR LOWER(c.name) LIKE LOWER(CONCAT('%', :q, '%'))
                      OR LOWER(c.cityCode) LIKE LOWER(CONCAT(:q, '%')))
      AND (:countryCode IS NULL OR UPPER(c.countryCode) = UPPER(:countryCode))
      AND (:active IS NULL OR c.active = :active)
    """)
Page<City> search(@Param("q") String q,
                  @Param("countryCode") String countryCode,
                  @Param("active") Boolean active,
                  Pageable pageable);
```

**Option B — JPA `Specification`** (more code, scales to many filters)

Use Option A here. Then use **Option B in Flight Ops and Pricing**, where the flight-instance search has six or seven optional filters and the `@Query` becomes unreadable. Writing one `CitySpecification` now as a learning exercise is worthwhile even if you ship Option A.

**Always return a `PageResponse<T>` envelope, not Spring's raw `Page`.** Serialised `Page` includes internal `Pageable` structure that changes between Spring versions and leaks implementation detail into your public contract:

```json
{
  "content": [ ... ],
  "page": 0,
  "size": 20,
  "totalElements": 43,
  "totalPages": 3,
  "last": false
}
```

Write `PageResponse<T>` once with a `static <T> PageResponse<T> from(Page<?> page, List<T> content)` factory. You'll reuse it in six more services.

**Cap the page size.** `size=100000` is a denial-of-service in one query parameter. Clamp to 100 in the controller.

---

## 10. Delete semantics & cross-service referential integrity

This is the conceptually interesting part of an otherwise routine CRUD service, and the pattern recurs everywhere in AirLinq.

### Inside this service

`DELETE /api/cities/{id}` — a city with airports must not vanish. Options:

1. **Reject:** `if (airportRepository.existsByCityId(id)) throw new ResourceInUseException(...)` → `409` with a message naming the count. **Do this.**
2. Cascade-delete the airports. Never do this for master data; one mistaken click destroys a country's airports.

`DELETE /api/airport/{id}` — set `active = false`. Return `204`.

### Across services — the actual problem

Flight Ops stores `originAirportId = 12`. Location Service has no idea that reference exists; there is no foreign key across database boundaries, and there shouldn't be. So what happens when an admin deletes airport 12?

Three approaches, in increasing order of correctness and cost:

| Approach | How | Verdict |
|---|---|---|
| **Soft delete only** | `active = false`; the row stays, so old flight lookups still resolve and simply show an inactive airport | **Use this.** Correct behaviour for one line of code |
| Ask before deleting | Location Service Feign-calls Flight Ops to check for references | Creates a circular dependency between the two services. Avoid |
| Publish an event | `AirportDeactivated` on a message broker; Flight Ops reacts | The genuinely correct distributed answer, and out of scope until you add Kafka |

**The principle to carry forward:** in a database-per-service system, deletes are soft by default. Hard deletes are only safe for rows nothing else could possibly reference. You'll make exactly this decision again for airlines, aircraft, flights, and fares.

Corollary: Flight Ops should validate that an airport is `active` at flight-*creation* time, and tolerate an inactive airport at flight-*read* time. Write that down now; you'll thank yourself when you get there.

---

## 11. Caching

Airport data changes maybe once a month. It's read on every single flight search. That's the textbook cache profile — and the first place in AirLinq where caching is clearly justified rather than premature.

```java
@Cacheable(value = "airports", key = "#id")
public AirportResponse getById(Long id) { ... }

@CacheEvict(value = "airports", key = "#id")
public AirportResponse update(Long id, UpdateAirportRequest req) { ... }

@CacheEvict(value = "airports", allEntries = true)
public void delete(Long id) { ... }
```

Setup: `spring-boot-starter-cache` + `@EnableCaching`, with Caffeine as the provider and a 1-hour TTL. In-memory per instance is fine — you run one instance, and stale reference data for an hour is harmless.

Two cautions:

- **`@Cacheable` on a method called from within the same class does nothing.** Spring's proxy is bypassed on self-invocation. If `getById` is called internally by `create`, the annotation is silently ignored.
- **Never cache the search or list endpoints.** Every distinct filter combination becomes a cache key, and you'll fill the heap with single-use entries.

If caching feels like a distraction right now, skip it and come back — everything else works without it. But it's a genuinely good concept to have in the project, and this is the right service for it.

---

## 12. The Feign contract you are publishing

Flight Ops Service will declare something like this. Design your responses so this works cleanly, and keep it stable — a breaking change here breaks a service you haven't written yet.

```java
@FeignClient(name = "location-service")
public interface LocationClient {

    @GetMapping("/api/airport/{id}")
    AirportResponse getAirportById(@PathVariable("id") Long id);

    @GetMapping("/api/cities/{id}")
    CityResponse getCityById(@PathVariable("id") Long id);
}
```

Three obligations this places on you:

1. **Stable JSON field names.** Renaming `iataCode` to `code` later silently breaks Flight Ops at runtime with no compile error. Pick names once.
2. **Meaningful status codes.** Feign turns a `404` into a `FeignException.NotFound`, which Flight Ops can catch and translate into "origin airport not found". If you return `200` with a null body instead, Flight Ops gets a `NullPointerException` three layers deep.
3. **A bulk endpoint, eventually.** When Flight Ops renders 50 search results it needs ~100 airport lookups. Add `GET /api/airport/bulk?ids=1,2,3` returning a list, and have Flight Ops call it once. You don't need this today — build it when Flight Ops actually hurts — but shape the response DTO so a list of it is natural.

**The internal endpoints question.** Some teams expose a separate `/internal/**` path for service-to-service calls, excluded from the gateway's public routes. It's cleaner in principle. For this project the public `GET`s are readable by any authenticated user anyway, so there's nothing to hide — reuse them, and note the alternative in your Future Improvements.

---

## 13. Error handling

Reuse the `ApiError` shape and `GlobalExceptionHandler` from User Service. New codes for this service:

| Exception | Status | Code |
|---|---|---|
| `MethodArgumentNotValidException` | 400 | `VALIDATION_FAILED` |
| `MethodArgumentTypeMismatchException` | 400 | `INVALID_PARAMETER` |
| `AccessDeniedException` | 403 | `ACCESS_DENIED` |
| `ResourceNotFoundException` (city) | 404 | `CITY_NOT_FOUND` |
| `ResourceNotFoundException` (airport) | 404 | `AIRPORT_NOT_FOUND` |
| `DuplicateResourceException` | 409 | `CITY_CODE_EXISTS` / `AIRPORT_CODE_EXISTS` |
| `ResourceInUseException` | 409 | `CITY_HAS_AIRPORTS` |
| `InvalidStateException` | 409 | `CITY_NOT_ACTIVE` |

`MethodArgumentTypeMismatchException` is new and worth handling explicitly: `GET /api/cities/abc` where a `Long` is expected produces an ugly 500 by default. One handler turns it into a clean 400.

Carry a `code` field distinct from the HTTP status. The frontend switches on `CITY_HAS_AIRPORTS` to show a specific message; it can't do that with a bare `409`.

---

## 14. Configuration & Docker

`application.yml` — identical to User Service except:

```yaml
server:
  port: 5004

spring:
  application:
    name: location-service
  datasource:
    url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_location_db}?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
  cache:
    type: caffeine
    caffeine:
      spec: maximumSize=500,expireAfterWrite=1h
```

**No `jwt.secret` needed here.** This service never signs or verifies tokens — it only reads headers. If you copied the JWT config across, delete it. Every unnecessary secret in a service is a secret that can leak.

Compose fragment mirrors User Service with its own `mysql-location` container, `airlinq_location_db`, and the same healthcheck-gated `depends_on`. Don't reuse one MySQL container across services — the whole point of database-per-service is that they're independently deployable and independently breakable.

### Seed data

Unlike users, this service is useless while empty — you can't create a flight without airports. Add a `CommandLineRunner` behind a profile or an `if (cityRepository.count() == 0)` guard, seeding 8–10 Indian cities and their airports:

`BOM` Mumbai · `DEL` Delhi · `BLR` Bengaluru · `HYD` Hyderabad · `MAA` Chennai · `CCU` Kolkata · `AMD` Ahmedabad · `GOI` Goa · `COK` Kochi · `PNQ` Pune

Include at least one multi-airport city if you want to exercise that path properly — Delhi with `DEL` plus a second entry, or add London with `LHR`/`LGW`, which also gives you a non-`Asia/Kolkata` timezone to test against. A single-timezone dataset will hide every timezone bug until Flight Ops.

---

## 15. Implementation order (build checklist)

- [ ] **1.** Generate the module, add it to the parent POM. Dependencies: web, data-jpa, validation, security, eureka-client, cache, mysql, lombok. **No jjwt.**
- [ ] **2.** Decide the shared-code question from section 6.1 — `airlinq-common` module or copy-paste. Act on it now.
- [ ] **3.** `application.yml`, MySQL container. Boot with no entities; confirm clean startup.
- [ ] **4.** `Auditable` mapped superclass, `City` entity. Restart, verify the `cities` table.
- [ ] **5.** `Airport` entity with `@ManyToOne(fetch = LAZY)`. Verify the FK and index appear.
- [ ] **6.** Repositories with the derived query methods.
- [ ] **7.** DTOs + validation annotations + `PageResponse<T>`.
- [ ] **8.** `GlobalExceptionHandler` + new exception types. Before the logic, as always.
- [ ] **9.** `CityServiceImpl` + `CityController`: create, getById, update. Test on `:5004` directly.
- [ ] **10.** City list, search, `exists`, delete-with-guard. Test the 409 path explicitly.
- [ ] **11.** `AirportServiceImpl` + `AirportController`: all six endpoints, including nested city mapping and timezone inheritance.
- [ ] **12.** Copy `SecurityConfig` + `HeaderAuthenticationFilter`; add `@PreAuthorize` to every write method.
- [ ] **13.** Seed data runner.
- [ ] **14.** Caching on `getById` for both entities, with eviction on update/delete.
- [ ] **15.** Eureka client on; confirm `LOCATION-SERVICE` at `:8761`.
- [ ] **16.** Gateway routes. Re-run every test through `:8080` with real admin and user tokens from User Service.
- [ ] **17.** Dockerfile + compose entry. `docker compose up --build`, re-test.

Same discipline as before: steps 9–11 run standalone on `:5004`. Bring the gateway in at step 16, once the service is known-good.

---

## 16. Testing plan

| # | Case | Expect |
|---|---|---|
| 1 | Create city as ADMIN | 201, `cityCode` uppercased even if sent lowercase |
| 2 | Create city as USER | 403 |
| 3 | Duplicate `cityCode` | 409 `CITY_CODE_EXISTS` |
| 4 | `cityCode` = "BOMB" (4 chars) | 400 with `fieldErrors.cityCode` |
| 5 | Invalid timezone `"Asia/Atlantis"` | 400 |
| 6 | `latitude` = 200 | 400 |
| 7 | Update city without changing its code | 200, **not** a spurious 409 |
| 8 | `GET /api/cities/exists/BOM` | 200 `{exists:true}` |
| 9 | `GET /api/cities/exists/ZZZ` | 200 `{exists:false}`, not 404 |
| 10 | `GET /api/cities/abc` | 400 `INVALID_PARAMETER`, not 500 |
| 11 | Search `?q=mum` | Matches "Mumbai" case-insensitively |
| 12 | Search `?size=99999` | Clamped to 100 |
| 13 | Create airport, valid city | 201, response has nested `city` object |
| 14 | Create airport, `cityId` = 9999 | 404 `CITY_NOT_FOUND` |
| 15 | Create airport under an inactive city | 409 `CITY_NOT_ACTIVE` |
| 16 | Create airport with no `timezone` | 201, inherits the city's zone |
| 17 | Two airports, no `icaoCode` on either | Both succeed (nullable unique) |
| 18 | `GET /api/airport/cityId/{id}` for a 2-airport city | Both returned |
| 19 | Delete city that has airports | 409 `CITY_HAS_AIRPORTS` |
| 20 | Delete airport, then `GET` it | Still resolves, `active: false` |
| 21 | Any endpoint with no token | 401 at the gateway |
| 22 | Second `GET /api/airport/{id}` | No SQL in the log (cache hit) |

Test #22 needs `show-sql: true`. Watching the query disappear on the second call is the clearest possible proof the cache is wired correctly.

**Automated:** unit-test `AirportServiceImpl` with mocked repositories for the four failure branches of `create`; integration-test the city search against H2 with a handful of seeded rows.

---

## 17. Common mistakes to avoid

1. **Storing a UTC offset instead of an IANA zone id.** `+05:30` is a fact about one moment; `Asia/Kolkata` is a fact about a place. Daylight saving makes the difference real for every non-Indian route.
2. **Bidirectional `@OneToMany` on `City`.** Brings lazy-loading serialisation failures and cascade surprises for no benefit here.
3. **Not validating the timezone string.** One line prevents a class of bug that would otherwise surface three services later: `ZoneId.getAvailableZoneIds().contains(tz)`, or `ZoneId.of(tz)` in a try/catch. Write it as a custom `@ValidTimezone` annotation if you want the practice.
4. **Forgetting `existsByCodeAndIdNot` on update** → can't save a record without changing its code.
5. **Returning a bare `cityId` on the airport response.** Forces Flight Ops into N+1 calls on every search.
6. **Returning Spring's `Page` directly.** Leaks internal structure into your API contract.
7. **Uncapped page size.**
8. **Hard-deleting airports.** Orphans every flight that references them.
9. **Computing `airportCount` inside a list mapper** → one extra query per row.
10. **Caching search results.** Unbounded keyspace, near-zero hit rate.
11. **Case-sensitive code lookups.** Normalise to uppercase on write *and* on query, or `bom` won't find `BOM`.
12. **Sharing one MySQL container across services** because it's convenient. It quietly abandons the pattern the whole project is meant to demonstrate.

---

## 18. What "done" looks like

- `docker compose up --build` brings up user-service, location-service, their two MySQL containers, Eureka, and the gateway.
- Both services show `UP` at `:8761`.
- All 22 test cases pass through the gateway on `:8080`.
- Seed data is present: ≥8 cities, ≥9 airports, at least one multi-airport city, at least two distinct timezones.
- An admin token performs writes; a user token gets `403` on every write and `200` on every read.
- You have the ids of two valid, active airports written down — **Flight Ops needs exactly these to create its first flight.**

---

### What comes next, and why

**Airline Service (5002)** is next. It's the first service that *consumes* another over Feign: when an `AIRLINE_OWNER` creates an airline, it calls User Service to confirm the owner id is real and carries the right role. That introduces the problems this service let you skip — what to do when the remote call times out, how to map a `FeignException` into a sensible status code, and why Resilience4j is on the Future Improvements list.

After that, **Flight Ops (5005)** becomes the first service to consume *two* providers (Airline + Location) and to reason about time across zones. The timezone field you're storing here is the reason that service will work.
