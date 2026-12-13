# AirLinq — Location Service (Cities & Airports)

> Port: **5004** · Database: **airlinq_location_db** · Registers with: **Eureka (8761)** as `location-service` · Exposed publicly only through: **API Gateway (8080)**

Location Service is the reference-data service for cities and airports. It is a leaf provider: it calls no other service. Flight Ops Service calls it over Feign to validate airports when a flight is created.

---

## Table of Contents

1. [Scope](#1-scope)
2. [High Level Design (HLD)](#2-high-level-design-hld)
3. [Authorization model](#3-authorization-model)
4. [Domain model and design decisions](#4-domain-model-and-design-decisions)
5. [Low Level Design (LLD)](#5-low-level-design-lld)
6. [Database design](#6-database-design)
7. [API contract](#7-api-contract)
8. [Delete semantics and cross-service references](#8-delete-semantics-and-cross-service-references)
9. [API consumed by other services](#9-api-consumed-by-other-services)
10. [Error handling](#10-error-handling)
11. [Configuration](#11-configuration)

---

## 1. Scope

| Capability | Notes |
|---|---|
| City CRUD | `SYSTEM_ADMIN`-managed master data; delete is soft |
| City listing | Paginated list of all cities, and of cities in a country |
| City existence check | `GET /api/cities/exists/{cityCode}` returns a boolean |
| Airport CRUD | Each airport belongs to exactly one city; delete is soft |
| Airports by city | Active airports for a city |

**Consumers**

| Consumer | Call | Purpose |
|---|---|---|
| Flight Ops Service (5005) | `GET /api/airport/{id}` | Validate origin/destination airports exist and are active when a flight is created |
| Client | City and airport `GET` endpoints | Lookup lists |

Flights, routes and schedules belong to Flight Ops Service.

---

## 2. High Level Design (HLD)

### 2.1 Position in the platform

```
        Client
           |
           v
     API Gateway :8080   (JWT validation, forwards X-User-* headers)
           |
           v
  Location Service :5004  <---- Feign GET /api/airport/{id} ---- Flight Ops Service :5005
           |
           v
  MySQL: airlinq_location_db

  Location Service calls nothing. It is a leaf provider.
```

### 2.2 Create-airport flow

```mermaid
sequenceDiagram
    participant A as Admin
    participant G as API Gateway
    participant L as Location Service
    participant DB as MySQL

    A->>G: POST /api/airport (Bearer token)
    G->>G: verify JWT
    G->>L: forward + X-User-Id/Email/Role
    L->>L: @PreAuthorize SYSTEM_ADMIN, @Valid AirportRequest
    L->>L: uppercase iataCode
    L->>DB: existsByIataCode(code)
    alt duplicate
        L-->>A: 409 DUPLICATE_RESOURCE
    else
        L->>DB: findById(cityId)
        alt city missing
            L-->>A: 404 RESOURCE_NOT_FOUND
        else
            L->>DB: INSERT airport (active = true)
            L-->>A: 201 AirportResponse (with nested city summary)
        end
    end
```

### 2.3 Flight Ops consuming this service

```mermaid
sequenceDiagram
    participant FO as Flight Ops Service
    participant E as Eureka
    participant L as Location Service

    FO->>E: resolve "location-service"
    E-->>FO: instance address
    FO->>L: GET /api/airport/{id}
    L-->>FO: {id, iataCode, name, timezone, active, city:{...}}
    FO->>FO: reject flight if airport missing or inactive
```

Flight Ops stores only `airportId`; it never stores airport names or queries `airlinq_location_db`.

---

## 3. Authorization model

The gateway validates the JWT and forwards `X-User-Id`, `X-User-Email`, `X-User-Role`. `HeaderAuthenticationFilter` turns these into a Spring `Authentication` with authority `ROLE_<role>`. `SecurityConfig` is stateless, permits `/actuator/health` and `/actuator/info`, and requires authentication for every other request. `@EnableMethodSecurity` enables `@PreAuthorize` on controller methods.

| Endpoint group | Role required |
|---|---|
| All `GET` on cities and airports | Any authenticated user |
| `POST` / `PUT` / `DELETE` on cities and airports | `SYSTEM_ADMIN` (`@PreAuthorize("hasRole('SYSTEM_ADMIN')")`) |

The gateway route itself does not restrict by role; role enforcement is in the service.

---

## 4. Domain model and design decisions

### 4.1 City (`cities`)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK, identity |
| `name` | String(100) | Not null |
| `cityCode` | String(3) | IATA metro code (e.g. `BOM`, `LON`). Unique, stored uppercase |
| `countryName` | String(100) | Not null |
| `countryCode` | String(2) | ISO 3166-1 alpha-2, stored uppercase |
| `stateOrRegion` | String(100) | Nullable |
| `timezone` | String(50) | IANA zone id, e.g. `Asia/Kolkata`. Not null |
| `latitude` / `longitude` | Double | Nullable |
| `active` | boolean | Soft-delete flag, default `true` |
| `createdAt` / `updatedAt` | LocalDateTime | Set by `@PrePersist` / `@PreUpdate` |

### 4.2 Airport (`airports`)

| Field | Type | Notes |
|---|---|---|
| `id` | Long | PK, identity |
| `name` | String(150) | Not null |
| `iataCode` | String(3) | Unique, stored uppercase |
| `icaoCode` | String(4) | Nullable, not unique-constrained |
| `city` | City | `@ManyToOne(fetch = LAZY, optional = false)`, column `city_id` |
| `timezone` | String(50) | IANA zone id. Column is not null |
| `latitude` / `longitude` | Double | Nullable |
| `terminalCount` | Integer | Nullable |
| `active` | boolean | Soft-delete flag, default `true` |
| `createdAt` / `updatedAt` | LocalDateTime | Set by `@PrePersist` / `@PreUpdate` |

### 4.3 Design decisions

- **Separate city metro code and airport IATA code.** They often coincide (`BOM`/`BOM`) but not always (London `LON` has `LHR`, `LGW`; New York `NYC` has `JFK`, `LGA`, `EWR`). Keeping both supports multi-airport cities.
- **`timezone` on the airport, as an IANA id.** Flight departure and arrival times are local to different airports, so each airport carries its own zone. IANA ids (`Asia/Kolkata`) are stored rather than offsets (`+05:30`) because offsets change with daylight saving.
- **Unidirectional `Airport -> City`.** No `@OneToMany` on `City`, which avoids N+1 loading, lazy-initialisation errors during serialisation and cascade surprises. "Airports in a city" is a single indexed query (`findByCityIdAndActiveTrue`).
- **Soft deletes.** Other services store airport ids; see [§8](#8-delete-semantics-and-cross-service-references).
- **Nested city summary on airport responses.** `AirportResponse` embeds `CitySummaryResponse` (id, name, cityCode, countryName, countryCode) so a consumer can render "Mumbai (BOM)" without a second call. `CitySummaryResponse` is deliberately smaller than `CityResponse`.

---

## 5. Low Level Design (LLD)

### 5.1 Package structure

```
location-service/src/main/java/com/airlinq/locationservice/
├── LocationServiceApplication.java
├── config/       SecurityConfig, HeaderAuthenticationFilter
├── controller/   CityController (/api/cities), AirportController (/api/airport)
├── service/      CityService, AirportService, impl/CityServiceImpl, impl/AirportServiceImpl
├── repository/   CityRepository, AirportRepository
├── entities/     City, Airport
├── dto/
│   ├── request/  CityRequest, AirportRequest   (one DTO each for create and update)
│   └── response/ CityResponse, CitySummaryResponse, AirportResponse, PageResponse, ApiError
└── exception/    ResourceNotFoundException, DuplicateResourceException,
                  ResourceInUseException, GlobalExceptionHandler
```

### 5.2 Repositories

```java
public interface CityRepository
        extends JpaRepository<City, Long>, JpaSpecificationExecutor<City> {
    Optional<City> findByCityCode(String cityCode);
    boolean existsByCityCode(String cityCode);
    boolean existsByCityCodeAndIdNot(String cityCode, Long id);   // update uniqueness
    Page<City> findByCountryCodeIgnoreCase(String countryCode, Pageable pageable);
}

public interface AirportRepository extends JpaRepository<Airport, Long> {
    Optional<Airport> findByIataCode(String iataCode);
    boolean existsByIataCode(String iataCode);
    boolean existsByIataCodeAndIdNot(String iataCode, Long id);
    List<Airport> findByCityId(Long cityId);
    List<Airport> findByCityIdAndActiveTrue(Long cityId);
    long countByCityId(Long cityId);
    boolean existsByCityId(Long cityId);                          // city delete guard
}
```

`existsBy...AndIdNot` is used on update so that saving a record without changing its code does not raise a spurious duplicate error.

### 5.3 Service-layer rules

| Operation | Behaviour |
|---|---|
| City create | Uppercase `cityCode` and `countryCode`; `existsByCityCode` -> `DuplicateResourceException`; save with `active = true` |
| City update | Load or 404; `existsByCityCodeAndIdNot` -> 409; overwrite all request fields |
| City delete | Load or 404; `existsByCityId` -> `ResourceInUseException`; else set `active = false` |
| City response | `airportCount` populated via `countByCityId` (also for each row in list responses) |
| Airport create | Uppercase `iataCode`; `existsByIataCode` -> 409; load city or 404; save with `active = true` |
| Airport update | Load or 404; `existsByIataCodeAndIdNot` -> 409; load city or 404; overwrite all request fields |
| Airport delete | Load or 404; set `active = false` |
| Airports by city | `findByCityIdAndActiveTrue` (active airports only) |

Both service implementations are annotated `@Transactional` at class level.

---

## 6. Database design

Schema is generated by Hibernate (`ddl-auto: update`) from the entities.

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
    active          BOOLEAN      NOT NULL,
    created_at      DATETIME     NOT NULL,
    updated_at      DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY cities_city_code (city_code),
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
    active         BOOLEAN      NOT NULL,
    created_at     DATETIME     NOT NULL,
    updated_at     DATETIME,
    PRIMARY KEY (id),
    UNIQUE KEY uk_airports_iata (iata_code),
    KEY idx_airports_city (city_id),
    FOREIGN KEY (city_id) REFERENCES cities (id)
);
```

- `idx_airports_city` backs the airports-by-city query.
- `idx_cities_country_code` backs the cities-by-country query.
- The `airports -> cities` FK is inside this service's own database. No other service's database has an FK into these tables.

---

## 7. API contract

Base URL through the gateway: `http://localhost:8080`. The gateway route `location-service` matches `/api/cities/**` and `/api/airport/**` and forwards to `lb://location-service`.

### 7.1 City endpoints

| Method | Endpoint | Role | Response |
|---|---|---|---|
| `POST` | `/api/cities` | SYSTEM_ADMIN | `201` `CityResponse` |
| `GET` | `/api/cities/{id}` | any | `CityResponse` |
| `GET` | `/api/cities/all` | any | `PageResponse<CityResponse>` (default size 20, sort `name`) |
| `GET` | `/api/cities/country/{countryCode}` | any | `PageResponse<CityResponse>` (case-insensitive match) |
| `GET` | `/api/cities/exists/{cityCode}` | any | `{ "cityCode": "BOM", "exists": true }` |
| `PUT` | `/api/cities/{id}` | SYSTEM_ADMIN | `CityResponse` |
| `DELETE` | `/api/cities/{id}` | SYSTEM_ADMIN | `204` (soft delete) |

Paginated endpoints accept standard Spring `page`, `size`, `sort` query parameters.

**`CityRequest`** (create and update)

| Field | Rules |
|---|---|
| `name` | `@NotBlank` |
| `cityCode` | `@NotBlank`, `^[A-Za-z]{3}$` |
| `countryName` | `@NotBlank` |
| `countryCode` | `@NotBlank`, `^[A-Za-z]{2}$` |
| `stateOrRegion` | optional |
| `timezone` | `@NotBlank` |
| `latitude`, `longitude` | optional |

```json
{
  "name": "Mumbai", "cityCode": "BOM", "countryName": "India", "countryCode": "IN",
  "stateOrRegion": "Maharashtra", "timezone": "Asia/Kolkata",
  "latitude": 19.0760, "longitude": 72.8777
}
```

**`CityResponse`**: `id, name, cityCode, countryName, countryCode, stateOrRegion, timezone, latitude, longitude, active, airportCount, createdAt`.

`/exists/{cityCode}` returns `200` with `exists: false` for an unknown code rather than `404`: the endpoint answers a question, and "no" is a successful answer.

### 7.2 Airport endpoints

| Method | Endpoint | Role | Response |
|---|---|---|---|
| `POST` | `/api/airport` | SYSTEM_ADMIN | `201` `AirportResponse` |
| `GET` | `/api/airport/{id}` | any | `AirportResponse` (returned even when inactive) |
| `GET` | `/api/airport/cityId/{cityId}` | any | `List<AirportResponse>` (active only) |
| `PUT` | `/api/airport/{id}` | SYSTEM_ADMIN | `AirportResponse` |
| `DELETE` | `/api/airport/{id}` | SYSTEM_ADMIN | `204` (soft delete) |

**`AirportRequest`** (create and update)

| Field | Rules |
|---|---|
| `name` | `@NotBlank` |
| `iataCode` | `@NotBlank`, `^[A-Za-z]{3}$` |
| `icaoCode` | optional, `^[A-Za-z]{4}$` |
| `cityId` | `@NotNull` |
| `timezone`, `latitude`, `longitude`, `terminalCount` | optional in the DTO; the `timezone` column is `NOT NULL`, so omitting it fails at the database (`409 CONSTRAINT_VIOLATION`) |

**`AirportResponse`**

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
  "city": { "id": 1, "name": "Mumbai", "cityCode": "BOM", "countryName": "India", "countryCode": "IN" },
  "createdAt": "2026-09-20T11:06:10"
}
```

### 7.3 Pagination envelope

Paginated endpoints return a `PageResponse<T>` rather than Spring's `Page`, so internal `Pageable` structure does not leak into the public contract:

```json
{ "content": [ ... ], "page": 0, "size": 20, "totalElements": 43, "totalPages": 3, "last": false }
```

---

## 8. Delete semantics and cross-service references

**Inside this service**

- `DELETE /api/cities/{id}` is rejected with `409 RESOURCE_IN_USE` if any airport (active or inactive) references the city; otherwise the city is marked `active = false`. Cascade-deleting airports is deliberately not supported.
- `DELETE /api/airport/{id}` marks the airport `active = false` and returns `204`.

**Across services**

Flight Ops stores `originAirportId` / `destinationAirportId`; there is no FK across database boundaries. Soft delete keeps the row, so existing flights still resolve their airports (and see `active: false`). Flight Ops rejects inactive airports only at flight-creation time.

| Alternative | Why not used |
|---|---|
| Hard delete | Leaves other services' stored ids pointing at nothing |
| Location Service asks Flight Ops before deleting | Creates a circular dependency between the two services |

---

## 9. API consumed by other services

Flight Ops Service declares:

```java
@FeignClient(name = "location-service", configuration = FeignConfig.class)
public interface LocationClient {
    @GetMapping("/api/airport/{id}")
    AirportResponse getAirportById(@PathVariable("id") Long id);
}
```

- The service is resolved by name through Eureka; the call goes service-to-service, not through the gateway. The caller's `X-User-*` headers are propagated by Flight Ops' Feign interceptor so `anyRequest().authenticated()` is satisfied.
- A missing airport returns `404` (never `200` with a null body). Flight Ops' Feign `ErrorDecoder` turns any non-2xx response from this service into a `RemoteServiceException` with code `LOCATION_SERVICE_UNAVAILABLE`.
- JSON field names (`iataCode`, `timezone`, `active`, `city`) form the contract and are kept stable.

---

## 10. Error handling

All errors use the `ApiError` envelope: `timestamp, status, error, code, message, path, fieldErrors`. The `code` field lets clients distinguish errors that share an HTTP status.

| Exception | Status | Code |
|---|---|---|
| `MethodArgumentNotValidException` | 400 | `VALIDATION_FAILED` (with `fieldErrors`) |
| `ConstraintViolationException` | 400 | `VALIDATION_FAILED` |
| `AccessDeniedException` | 403 | `ACCESS_DENIED` |
| `ResourceNotFoundException` (city or airport) | 404 | `RESOURCE_NOT_FOUND` |
| `DuplicateResourceException` (city code or IATA code) | 409 | `DUPLICATE_RESOURCE` |
| `ResourceInUseException` (city has airports) | 409 | `RESOURCE_IN_USE` |
| `DataIntegrityViolationException` | 409 | `CONSTRAINT_VIOLATION` |

The `message` carries the specific detail (for example `"City not found with id: 7"`).

---

## 11. Configuration

```yaml
server:
  port: 5004
spring:
  application:
    name: location-service
  datasource:
    url: jdbc:mysql://${DB_HOST:localhost}:${DB_PORT:3306}/${DB_NAME:airlinq_location_db}?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC
  jpa:
    hibernate:
      ddl-auto: update
eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://localhost:8761/eureka}
  instance:
    prefer-ip-address: true
    ip-address: 127.0.0.1
    non-secure-port: 5004
management:
  endpoints:
    web:
      exposure:
        include: health,info
```

- The service does not sign or verify JWTs; it trusts the gateway-forwarded headers. (`application.yml` still declares a `jwt.secret` property, which no code reads.)
- Under Docker Compose, the service shares the single `mysql` container with the other services but uses its own database, `airlinq_location_db`. It registers in Eureka by container hostname (`EUREKA_INSTANCE_HOSTNAME=location-service`, `EUREKA_INSTANCE_PREFERIPADDRESS=false`), and its healthcheck polls `/actuator/health` on port 5004. It is not published to the host; access is through the gateway.
