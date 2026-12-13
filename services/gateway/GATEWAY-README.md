# Gateway

**Port:** 8080 · **Eureka name:** `gateway` · **Database:** none · **Stack:** Spring Cloud Gateway (WebFlux), Spring Cloud LoadBalancer, Eureka client, JJWT

The gateway is the only public entry point of AirLinq. It validates the JWT once at the edge, replaces the token with trusted identity headers, and routes each request by path to a service that it resolves through Eureka. It has no business logic and no database. Authorization rules (roles, ownership) are enforced by each downstream service.

---

## Table of Contents

1. [Request Flow](#1-request-flow)
2. [Routes](#2-routes)
3. [JWT Authentication Filter](#3-jwt-authentication-filter)
4. [Public Paths](#4-public-paths)
5. [Identity Headers and Trust Model](#5-identity-headers-and-trust-model)
6. [Internal APIs Are Not Routed](#6-internal-apis-are-not-routed)
7. [Service Discovery and Load Balancing](#7-service-discovery-and-load-balancing)
8. [Configuration](#8-configuration)

---

## 1. Request Flow

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant G as Gateway :8080
    participant E as Eureka :8761
    participant S as Target service

    C->>G: GET /api/bookings/my<br/>Authorization: Bearer <jwt>
    G->>G: match route by path (no match -> 404)
    G->>G: strip client-supplied X-User-* headers
    G->>G: verify signature + expiry, read sub/email/role
    alt token missing, malformed, invalid or incomplete
        G-->>C: 401 (empty body)
    end
    G->>E: resolve lb://booking-service (cached registry)
    G->>S: forward with X-User-Id, X-User-Email, X-User-Role
    S->>S: HeaderAuthenticationFilter -> SecurityContext -> @PreAuthorize
    S-->>G: response
    G-->>C: response
```

---

## 2. Routes

Defined in `src/main/resources/application.yml`. Paths are forwarded unchanged (no prefix stripping or rewriting).

| Route id | Target (`lb://` + Eureka name) | Paths |
|---|---|---|
| `user-service` | `lb://user-service` | `/auth/**`, `/api/users/**` |
| `location-service` | `lb://location-service` | `/api/cities/**`, `/api/airport/**` |
| `airline-service` | `lb://airline-service` | `/api/airline/**`, `/api/aircraft/**` |
| `flight-service` | `lb://flight-ops-service` | `/api/flight/**`, `/api/schedule/**`, `/api/flight-instance/**` |
| `pricing-service` | `lb://pricing-service` | `/api/fares/**`, `/api/pricing/**` |
| `seat-service` | `lb://seat-service` | `/api/seat-maps/**`, `/api/seat-instances/**` |
| `booking-service` | `lb://booking-service` | `/api/bookings/**` |
| `payment-service` | `lb://payment-service` | `/api/payments/**` |
| `notification-service` | `lb://notification-service` | `/api/notifications/**` |

The flight route id is `flight-service` (the module name) but its target is `flight-ops-service`, the `spring.application.name` that the service registers in Eureka.

---

## 3. JWT Authentication Filter

`filter/JwtAuthenticationFilter` is a Spring Cloud Gateway `GlobalFilter`, so it runs for every request that matched a route. `security/JwtService` does the token parsing.

| Step | Behaviour |
|---|---|
| 1. Strip identity headers | `X-User-Id`, `X-User-Email` and `X-User-Role` sent by the client are removed on every request, public ones included, so a client cannot forge an identity. |
| 2. Public path check | Paths starting with `/auth/` and the exact path `/api/payments/webhook` skip authentication (see [§4](#4-public-paths)). |
| 3. Header format | `Authorization` must be present and start with `Bearer `, otherwise `401`. |
| 4. Signature and expiry | JJWT verifies the signature with an HMAC key built from `jwt.secret` (`Keys.hmacShaKeyFor`, so the secret must be at least 32 bytes) and rejects expired tokens. Failure returns `401`. |
| 5. Required claims | `sub` (user id), `email` and `role` must all be present, otherwise `401`. |
| 6. Forward | The three claims are added as `X-User-Id`, `X-User-Email`, `X-User-Role` and the request is forwarded. |

Rejections are a bare `401` with no body. The gateway shares the HMAC secret (`JWT_SECRET_KEY`) with user-service, which issues the tokens (subject = user id, claims `email` and `role`, expiry from `JWT_EXPIRATION_MS`, default 24 h). The gateway validates tokens locally and never calls user-service.

---

## 4. Public Paths

| Path | Why it is public |
|---|---|
| `/auth/**` | Signup and login: the caller has no token yet. |
| `/api/payments/webhook` | Razorpay calls it server-to-server and cannot send a user JWT. payment-service authenticates the call by verifying the HMAC in `X-Razorpay-Signature` over the raw request body, and de-duplicates deliveries by `X-Razorpay-Event-Id` (or a hash of the body when the header is absent). |

The webhook exemption is an exact path match. Every other `/api/payments/**` endpoint still requires a JWT.

---

## 5. Identity Headers and Trust Model

```text
Client --(Bearer JWT)--> Gateway --(X-User-Id / X-User-Email / X-User-Role)--> Service
                                                                                  |
                                       Feign interceptor copies X-User-* -------> Service
```

- **Downstream authentication.** Each service has a `HeaderAuthenticationFilter` that builds a `UsernamePasswordAuthenticationToken` from the headers: principal = user id (`Long`), authority = `ROLE_<role>`, details = email. If any header is missing (or the id is not numeric) the request stays anonymous. The gateway does not remove the `Authorization` header, but services ignore it and never parse the JWT.
- **Authorization lives in the services.** The gateway does not check roles. Roles (`USER`, `AIRLINE_OWNER`, `SYSTEM_ADMIN`) and ownership rules are enforced with `@PreAuthorize` and service-level checks in each service.
- **Service-to-service calls** go directly between services through Eureka, not through the gateway. Each calling service's `FeignRequestInterceptor` copies the three `X-User-*` headers from the inbound request onto the outbound Feign call, so the callee sees the original user.
- **Why the headers can be trusted.** The gateway always overwrites them, and in Docker Compose only the gateway (8080) and the Eureka dashboard (8761) publish ports among the application containers. The business services are reachable only on the private compose network.

---

## 6. Internal APIs Are Not Routed

These controllers serve service-to-service calls only:

| Path | Owner | Called by |
|---|---|---|
| `/internal/seat-instances/**` | seat-service | booking-service (hold, confirm, release, cancel) |
| `/internal/bookings/**` | booking-service | payment-service (booking lookup) |
| `/internal/payments/**` | payment-service | booking-service (refunds) |

The owning services mark `/internal/**` as `permitAll` in their security config, so these endpoints rely on two things: no gateway route matches `/internal/**` (an outside request gets `404` before any service sees it), and the services are reachable only on the private network. This keeps state-changing operations such as holding and confirming seats or issuing refunds out of the public API, even for a client holding a valid token. The E2E script (`scripts/e2e/booking-flow.mjs`) asserts that these paths are not reachable through the gateway.

---

## 7. Service Discovery and Load Balancing

- `lb://<name>` URIs are resolved by Spring Cloud LoadBalancer against the gateway's local copy of the Eureka registry, which the Eureka client refreshes periodically. No host or port is hard-coded.
- With several instances registered under one name, LoadBalancer spreads requests across them (round-robin by default).
- A newly started service becomes routable only after it has registered and the gateway's registry cache has refreshed, which can take up to a minute.
- See [EUREKA-SERVER-README.md](../eureka-server/EUREKA-SERVER-README.md) for registration details.

---

## 8. Configuration

| Property | Value | Purpose |
|---|---|---|
| `server.port` | `8080` | Public entry point |
| `jwt.secret` | `${JWT_SECRET_KEY}` | HMAC key for token verification. Must match user-service. |
| `eureka.client.service-url.defaultZone` | `${EUREKA_URL:http://localhost:8761/eureka}` | Registry location |
| `eureka.instance.prefer-ip-address` / `ip-address` | `true` / `127.0.0.1` | Local runs. In Docker Compose this is overridden with `EUREKA_INSTANCE_PREFERIPADDRESS=false` and `EUREKA_INSTANCE_HOSTNAME=gateway`. |
| `management.endpoints.web.exposure.include` | `health,info` | `/actuator/health` is used by the Docker Compose health check |

In Docker Compose the gateway starts once `eureka-server` is healthy. It does not wait for the business services, because routes resolve lazily through Eureka.

| Source file | Responsibility |
|---|---|
| `GatewayApplication` | Spring Boot entry point |
| `filter/JwtAuthenticationFilter` | Header stripping, public-path check, JWT validation, identity header injection |
| `security/JwtService` | HMAC key setup, claim parsing, token validity check |
