# AirLinq: Airline Ticket Booking Platform

A backend for booking airline tickets, built as Java/Spring Boot microservices. Airlines publish flights, fares and seat maps. Customers search, hold seats, pay through Razorpay, and get refunded when they cancel.

The focus is on **correctness under concurrency and partial failure**. Two customers can never book the same seat. A double-clicked "Pay" never charges twice. A crash between "payment captured" and "booking confirmed" never loses a booking.

**Stack:** Java 21 · Spring Boot 4 · Spring Cloud (Gateway, Eureka, OpenFeign) · MySQL 8 · Hibernate · JWT · Razorpay · Docker Compose

---

## Architecture

```mermaid
flowchart LR
    client([Client / Postman]) -->|HTTPS + JWT| gw
    rzp([Razorpay]) -.->|webhook, HMAC-signed| gw

    subgraph edge [Edge]
        gw[API Gateway :8080<br/>JWT validation, routing]
        eureka[(Eureka :8761<br/>service registry)]
    end

    subgraph services [Business services, one database each]
        user[user-service :5001<br/>auth, users, roles]
        loc[location-service :5004<br/>cities, airports]
        air[airline-service :5002<br/>airlines, aircraft]
        flt[flight-ops-service :5005<br/>flights, schedules, instances]
        prc[pricing-service :5006<br/>fares, dynamic pricing, quotes]
        seat[seat-service :5007<br/>seat maps, seat holds]
        bkg[booking-service :5003<br/>booking saga]
        pay[payment-service :5010<br/>payments, refunds, outbox]
    end

    gw --> user & loc & air & flt & prc & seat & bkg & pay

    air --> user
    flt --> air & loc
    prc --> air & flt
    seat --> air & flt
    bkg --> flt & prc
    bkg ==>|/internal hold, confirm, release| seat
    bkg ==>|/internal refunds| pay
    pay ==>|/internal confirm| bkg
    pay -.-> rzp

    services -. register / discover .-> eureka
    gw -. discover .-> eureka
```

- **One database per service** (`airlinq_user_db`, `airlinq_booking_db`, …). No service reads another's tables; all cross-service data goes over HTTP.
- **The gateway is the only public entry point.** It validates the JWT once and forwards `X-User-Id`, `X-User-Email` and `X-User-Role` downstream. Each service enforces its own role rules.
- **`/internal/**` APIs** (thick arrows above) are never routed by the gateway. Only other services can reach them, inside the private network.
- **Service discovery** through Eureka. Services call each other by name (`lb://seat-service`) with OpenFeign and client-side load balancing.

### Roles

| Role | Can do |
|---|---|
| `SYSTEM_ADMIN` | Manage cities and airports, approve or reject airlines |
| `AIRLINE_OWNER` | Register an airline, add aircraft, create flights, schedules, seat maps and fares |
| `USER` | Search flights, view seat maps, get quotes, book, pay, cancel |

---

## Booking flow

```mermaid
sequenceDiagram
    autonumber
    actor C as Customer
    participant G as Gateway
    participant B as booking-service
    participant P as pricing-service
    participant S as seat-service
    participant Pay as payment-service
    participant R as Razorpay

    C->>G: POST /api/pricing/quotes
    G->>P: quote for flight + cabin + passengers
    P-->>C: quoteId, total, expires in 15 min

    C->>G: POST /api/bookings (Idempotency-Key)
    G->>B: create booking
    B->>P: re-validate quote
    B->>S: /internal hold seats (all-or-nothing)
    S-->>B: holdRef + expiry
    B-->>C: PAYMENT_PENDING, pay-by deadline

    C->>G: POST /api/payments/orders
    G->>Pay: create order
    Pay->>R: create Razorpay order
    C->>R: checkout
    R-->>Pay: webhook / client verify (HMAC checked)
    Note over Pay: CAPTURED + outbox event,<br/>same DB transaction
    Pay->>B: /internal confirm (outbox relay, retried)
    B->>S: /internal confirm seats
    B-->>C: CONFIRMED
```

If anything fails partway through, the saga compensates. A failed hold releases any seats it already grabbed. An unpaid booking expires and its seats are freed. A payment captured for a booking that can no longer be confirmed is refunded automatically.

### State machines

```mermaid
stateDiagram-v2
    direction LR
    [*] --> INITIATED
    INITIATED --> PAYMENT_PENDING: seats held
    INITIATED --> FAILED: hold rejected
    INITIATED --> CANCELLED: user cancels
    PAYMENT_PENDING --> CONFIRMED: payment captured
    PAYMENT_PENDING --> EXPIRED: pay-by deadline passed
    PAYMENT_PENDING --> CANCELLED: user cancels
    EXPIRED --> CONFIRMED: late payment, seats re-held
    PAYMENT_PENDING --> FAILED: paid but seats lost (auto refund)
    EXPIRED --> FAILED: paid but seats lost (auto refund)
    CONFIRMED --> CANCELLED: user cancels (refund)
```

Every transition is a conditional `UPDATE … WHERE status IN (allowed sources)`. If a payment confirmation and an expiry job race on the same booking, exactly one of them wins, and the loser sees zero rows updated and backs off.

| Entity | States |
|---|---|
| Seat instance | `AVAILABLE → HELD → BOOKED`, plus `BLOCKED` |
| Payment | `CREATED → CAPTURED → REFUND_PENDING → REFUNDED`, or `FAILED` |
| Outbox event | `PENDING → DONE`, or `DEAD` after max retries (dead letter) |

---

## Design highlights

### Concurrency
- **No double-booking without distributed locks.** A seat hold is a single conditional `UPDATE … WHERE status = 'AVAILABLE'`, so the database decides who wins. A test fires 100 threads at one seat and asserts exactly one succeeds.
- **Deadlock-free multi-seat holds.** Seats are always locked in ascending id order, and a hold is all-or-nothing. A test runs 60 overlapping multi-seat holds and checks InnoDB for zero deadlocks.
- **Optimistic locking** (`@Version`) on fares and bookings, so concurrent edits fail loudly instead of overwriting each other.
- **Lazy expiry plus a background sweeper.** Expired holds count as free the moment they lapse, even before the sweeper job cleans them up.

### Idempotency and distributed consistency
- **Idempotent booking creation.** An `Idempotency-Key` header plus a SHA-256 fingerprint of the request means a replay returns the original booking. The same key with a different body is rejected. 20 concurrent duplicate submissions produce exactly one booking.
- **Orchestrated saga** in booking-service, with explicit compensation. It treats "definitely no" (release and fail) differently from "unknown outcome", such as a timeout (retry, never assume).
- **Transactional outbox** in payment-service. The payment status change and the "confirm booking" event are written in one transaction, then a relay delivers the event with lease-based claiming, exponential backoff and a dead-letter state. A test runs 8 concurrent relays and asserts each event is delivered exactly once.
- **Idempotent webhook consumer.** Razorpay webhooks are de-duplicated by event id, and signatures are checked with HMAC-SHA256 using a constant-time comparison.

### Pricing
- **Strategy pattern** pricing engine with pluggable rules: advance purchase, load factor, GST and convenience fee. The combined multiplier is clamped to 0.8–2.0×.
- `BigDecimal` money with per-line rounding.
- **Immutable price quotes** with a 15-minute TTL, so the customer pays exactly the price they were shown.

### Security
- Stateless JWT auth at the gateway, with three roles.
- Login accepts either username or email.
- BCrypt-hashed passwords.
- An optional bootstrap admin, configured through environment variables, which never modifies existing accounts.
- Internal APIs are unreachable from outside.

Each service has its own design doc covering its data model, APIs, concurrency decisions and trade-offs:

| Service | Design doc |
|---|---|
| Gateway | [GATEWAY-SERVICE-INTERVIEW-NOTES.md](services/gateway/GATEWAY-SERVICE-INTERVIEW-NOTES.md) |
| Eureka | [EUREKA-SERVER-INTERVIEW-NOTES.md](services/eureka-server/EUREKA-SERVER-INTERVIEW-NOTES.md) |
| Location | [LOCATION-SERVICE-README.md](services/location-service/LOCATION-SERVICE-README.md) |
| Airline | [AIRLINE-SERVICE-README.md](services/airline-service/AIRLINE-SERVICE-README.md) |
| Flight ops | [FLIGHT-OPS-SERVICE-README.md](services/flight-service/FLIGHT-OPS-SERVICE-README.md) |
| Pricing | [PRICING-SERVICE-README.md](services/pricing-service/PRICING-SERVICE-README.md) |
| Seat | [SEAT-SERVICE-README.md](services/seat-service/SEAT-SERVICE-README.md) |
| Booking | [BOOKING-SERVICE-README.md](services/booking-service/BOOKING-SERVICE-README.md) |
| Payment | [PAYMENT-SERVICE-README.md](services/payment-service/PAYMENT-SERVICE-README.md) |

---

## Running it

### With Docker Compose (recommended)

Requires Docker Desktop with about 4 GB of memory available.

```bash
cp .env.example .env        # then fill in DB_PASSWORD, JWT_SECRET_KEY (32+ chars), ADMIN_BOOTSTRAP_PASSWORD
docker compose up --build -d
docker compose ps           # wait until all 11 containers show (healthy)
```

| What | Where |
|---|---|
| API gateway | http://localhost:8080 |
| Eureka dashboard | http://localhost:8761 |
| MySQL | `localhost:3307` (3307 avoids clashing with a local MySQL) |

Payments use a built-in **fake gateway** by default, so no Razorpay account is needed. To use Razorpay test mode, set `PAYMENT_GATEWAY=razorpay` and the `RAZORPAY_*` keys in `.env`.

Stop the stack with `docker compose down`. Add `-v` to also delete the database volume.

### End-to-end test

A 21-step script drives the whole platform through the gateway the way a real client would. It covers admin setup, airline approval, aircraft, flights, schedules, seat maps, fares, search, quote, booking, an idempotent replay, a rival customer blocked from the same seats, payment, confirmation, cancellation with refund, and security edge cases (forged webhook, internal APIs not exposed).

```bash
GATEWAY_URL=http://localhost:8080 \
ADMIN_EMAIL=admin@airlinq.local ADMIN_PASSWORD=<your ADMIN_BOOTSTRAP_PASSWORD> \
node scripts/e2e/booking-flow.mjs
```

Requires Node 22+. Give the gateway about a minute after the containers turn healthy so Eureka registrations propagate.

### Unit and integration tests

```bash
./mvnw test
```

The integration tests (concurrency races, saga, outbox) run against a real local MySQL. They only run when `DB_PASSWORD` is set, and they use separate `airlinq_*_test_db` databases.

---

## Project layout

```
airlinq/
├── pom.xml                  # Maven multi-module root
├── Dockerfile               # one multi-stage image build for every service
├── docker-compose.yml       # MySQL + Eureka + gateway + 8 services, with health checks
├── scripts/e2e/             # end-to-end booking flow test
├── postman/                 # Postman collections
└── services/
    ├── eureka-server/  gateway/
    ├── user-service/  location-service/  airline-service/  flight-service/
    └── pricing-service/  seat-service/  booking-service/  payment-service/
```
