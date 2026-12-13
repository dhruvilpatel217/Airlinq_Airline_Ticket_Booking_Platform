# Kafka event contracts

Services talk asynchronously through two topics. Every event is published through a
transactional outbox (written in the same DB transaction as the state change, then relayed to
Kafka), so delivery is **at-least-once**: consumers must be idempotent.

| Topic | Producer | Key | Partitions | Consumers (group id) |
|---|---|---|---|---|
| `payment-events` | payment-service | `bookingRef` | 3 | `booking-service`, `notification-service` |
| `booking-events` | booking-service | `bookingRef` | 3 | `payment-service`, `notification-service` |

Keying by `bookingRef` sends every event of one booking to the same partition, so a consumer
sees them in the order they were produced.

## Format

- Value: UTF-8 JSON string (`StringSerializer`), no Java type headers, so producers and consumers
  share only this contract, not classes.
- Unknown fields must be ignored (`@JsonIgnoreProperties(ignoreUnknown = true)`), so a producer can
  add fields without breaking consumers.
- Unknown `eventType` values must be skipped, not failed.
- Money is a JSON number with 2 decimals; times are ISO-8601 UTC strings.

Common fields on every event:

| Field | Type | Notes |
|---|---|---|
| `eventId` | string | unique per event; consumers dedupe on it |
| `eventType` | string | see below |
| `occurredAt` | string (Instant) | |
| `bookingRef` | string | also the record key |

## payment-events

| eventType | When | Extra fields |
|---|---|---|
| `PAYMENT_CAPTURED` | payment captured (verify or webhook) | `paymentRef`, `userId`, `amount`, `currency` |
| `PAYMENT_REFUNDED` | refund completed at the gateway | `paymentRef`, `userId`, `amount`, `currency`, `refundId` |

`eventId` is deterministic: `PAYMENT_CAPTURED:<paymentRef>`, `PAYMENT_REFUNDED:<paymentRef>`.

```json
{"eventId":"PAYMENT_CAPTURED:PAY2QVMRE55GVF4","eventType":"PAYMENT_CAPTURED","occurredAt":"2026-12-13T14:58:07Z",
 "bookingRef":"AQJBX3ZW","paymentRef":"PAY2QVMRE55GVF4","userId":42,"amount":11847.70,"currency":"INR"}
```

## booking-events

| eventType | When |
|---|---|
| `BOOKING_CONFIRMED` | booking moved to CONFIRMED |
| `BOOKING_CANCELLED` | booking moved to CANCELLED |
| `BOOKING_EXPIRED` | booking moved to EXPIRED (pay-by deadline passed) |
| `BOOKING_FAILED` | booking moved to FAILED |
| `PAYMENT_REJECTED` | a captured payment could not be applied to the booking; the payment must be refunded |

Fields (all optional except the common ones):
`userId`, `contactEmail`, `flightNumber`, `departureUtc`, `totalAmount`, `currency`,
`passengerCount`, `paymentRef`, `refundRequired` (boolean), `reason`.

`eventId`: random UUID for state-change events (each transition happens at most once because it
is a conditional UPDATE); `PAYMENT_REJECTED:<paymentRef>` for rejections, so redelivery of the
same `PAYMENT_CAPTURED` cannot create a second rejection.

```json
{"eventId":"5b1c...","eventType":"BOOKING_CONFIRMED","occurredAt":"2026-12-13T14:58:08Z","bookingRef":"AQJBX3ZW",
 "userId":42,"contactEmail":"riya@example.com","flightNumber":"AQ-101","departureUtc":"2027-01-02T03:30:00Z",
 "totalAmount":11847.70,"currency":"INR","passengerCount":2,"paymentRef":"PAY2QVMRE55GVF4","refundRequired":false}
```

## Flows

1. **Confirm:** payment captured -> `PAYMENT_CAPTURED` -> booking-service confirms seats and the
   booking -> `BOOKING_CONFIRMED` -> payment-service sets `bookingOutcome=CONFIRMED`;
   notification-service sends the confirmation.
2. **Reject:** booking cannot accept the payment (seats lost, already paid by another payment,
   cancelled meanwhile, amount mismatch) -> `PAYMENT_REJECTED` -> payment-service sets
   `bookingOutcome=REJECTED` and refunds -> `PAYMENT_REFUNDED` -> notification-service.
3. **Cancel:** user cancels -> `BOOKING_CANCELLED` (notification); the refund itself is still
   requested over HTTP (`POST /internal/payments/refunds`) and ends in `PAYMENT_REFUNDED`.

## Failure handling (every consumer)

- Transient errors (downstream service or DB unavailable): retried in place with exponential
  backoff (1s, 2s, 4s ... 6 retries).
- Still failing, or a poison message (unparseable JSON): sent to a per-consumer dead-letter topic
  `<topic>.<group-id>.DLT`, e.g. `booking-events.notification-service.DLT`, and the partition moves on.
- Offsets are committed per record after the handler returns.
