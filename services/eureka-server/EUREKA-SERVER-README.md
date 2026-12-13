# Eureka Server

**Port:** 8761 · **Application name:** `eureka-server` · **Database:** none · **Stack:** Spring Cloud Netflix Eureka Server, Spring Boot Actuator

Eureka is the service registry of AirLinq. Every service registers under its `spring.application.name` at startup and renews its lease with heartbeats. The gateway and the OpenFeign clients resolve services by that name, so no host or port is hard-coded anywhere. Eureka has no business logic and stores the registry in memory only.

---

## Table of Contents

1. [Architecture](#1-architecture)
2. [Server Configuration](#2-server-configuration)
3. [Registered Services](#3-registered-services)
4. [Client Registration: Local vs Docker](#4-client-registration-local-vs-docker)
5. [How Services Are Resolved](#5-how-services-are-resolved)
6. [Health and Instance Lifecycle](#6-health-and-instance-lifecycle)

---

## 1. Architecture

```mermaid
flowchart LR
    client([Client]) --> gw[Gateway :8080]
    gw -- "lb://name" --> svc[Business services]
    svc -- "Feign @FeignClient(name)" --> svc
    gw -. "register + fetch registry" .-> eureka[(Eureka :8761)]
    svc -. "register + heartbeat + fetch registry" .-> eureka
```

Clients fetch the registry and cache it locally. A request is resolved against that local cache, so Eureka is not on the request path. If Eureka goes down, already-cached instances stay routable.

---

## 2. Server Configuration

`EurekaServerApplication` is a Spring Boot app annotated with `@EnableEurekaServer`. Its `application.yml`:

| Property | Value | Meaning |
|---|---|---|
| `server.port` | `8761` | Registry API (`/eureka/**`) and dashboard (`/`) |
| `eureka.client.register-with-eureka` | `false` | The server does not register itself |
| `eureka.client.fetch-registry` | `false` | It does not pull a registry from peers: a single standalone node |
| `eureka.server.enable-self-preservation` | `true` | Stops evicting instances when heartbeats drop sharply (see [§6](#6-health-and-instance-lifecycle)) |
| `management.endpoints.web.exposure.include` | `health,info` | `/actuator/health` backs the Docker Compose health check |

In Docker Compose, Eureka publishes port 8761 to the host, so the dashboard is at `http://localhost:8761`. Every Java service and the gateway declare `depends_on: eureka-server: condition: service_healthy`, so none start before the registry reports `UP`.

---

## 3. Registered Services

| Eureka name | Port | Module |
|---|---|---|
| `gateway` | 8080 | `services/gateway` |
| `user-service` | 5001 | `services/user-service` |
| `airline-service` | 5002 | `services/airline-service` |
| `booking-service` | 5003 | `services/booking-service` |
| `location-service` | 5004 | `services/location-service` |
| `flight-ops-service` | 5005 | `services/flight-service` |
| `pricing-service` | 5006 | `services/pricing-service` |
| `seat-service` | 5007 | `services/seat-service` |
| `payment-service` | 5010 | `services/payment-service` |
| `notification-service` | 5011 | `services/notification-service` |

The flight module registers as `flight-ops-service`. The gateway route and the Feign clients use that name, not the module name.

---

## 4. Client Registration: Local vs Docker

Every client has the same base config:

```yaml
eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://localhost:8761/eureka}
  instance:
    prefer-ip-address: true
```

user-service, location-service and the gateway also pin `ip-address: 127.0.0.1` and `non-secure-port`.

| Environment | What a service registers | Why |
|---|---|---|
| Local (`mvn spring-boot:run`) | Its IP (`127.0.0.1` where pinned) and port | All processes share one host, so loopback works for every caller. |
| Docker Compose | Its container name, for example `seat-service:5007` | Compose sets `EUREKA_URL=http://eureka-server:8761/eureka`, `EUREKA_INSTANCE_PREFERIPADDRESS=false` and `EUREKA_INSTANCE_HOSTNAME=<container name>`. |

The Docker override matters because a registered `127.0.0.1` would point each caller at its own container. Container names resolve through Docker DNS on the compose network.

---

## 5. How Services Are Resolved

Both consumers use Spring Cloud LoadBalancer over the locally cached registry. It picks one instance per request (round-robin by default).

| Consumer | Mechanism | Targets |
|---|---|---|
| Gateway | Route `uri: lb://<name>` | All nine business services (see [GATEWAY-README.md](../gateway/GATEWAY-README.md)) |
| airline-service | `@FeignClient(name = "user-service")` | user-service |
| flight-ops-service | `@FeignClient` | airline-service, location-service |
| pricing-service | `@FeignClient` | airline-service, flight-ops-service |
| seat-service | `@FeignClient` | airline-service, flight-ops-service |
| booking-service | `@FeignClient` | flight-ops-service, pricing-service, seat-service, payment-service |
| payment-service | `@FeignClient` | booking-service |

Feign calls go service-to-service directly, not through the gateway. Each service's `FeignRequestInterceptor` forwards the caller's `X-User-*` headers.

---

## 6. Health and Instance Lifecycle

None of these intervals are overridden in the config, so Spring Cloud's defaults apply.

| Event | Behaviour |
|---|---|
| Startup | The client registers its instance with Eureka. |
| Heartbeat | The client renews its lease every 30 s. |
| Missed heartbeats | An instance with no renewal for 90 s is evicted, unless self-preservation is active. |
| Registry refresh | Clients re-fetch the registry every 30 s. A new instance can therefore take up to about a minute to become routable through the gateway. |
| Graceful shutdown | The client deregisters itself. |
| Self-preservation | If renewals fall well below the expected rate, Eureka stops evicting. This guards against a network partition wiping the registry, at the cost of possibly keeping dead instances listed. |

Eureka's liveness comes from heartbeats alone. Container health in Docker Compose is a separate check: each service's `/actuator/health` must report `UP`.
