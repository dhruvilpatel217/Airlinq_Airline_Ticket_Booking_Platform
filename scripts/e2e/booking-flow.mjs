#!/usr/bin/env node
/**
 * AirLinq end-to-end smoke test: drives the WHOLE platform through the API gateway, exactly like
 * a client would, and asserts every step.
 *
 *   admin    : cities, airports, approves the airline
 *   owner    : airline, aircraft, flight, schedule, flight instances, seat map, seats, fares, baggage
 *   customer : search, lowest fare, seat map, quote, booking (idempotent), pay, verify, cancel -> refund
 *   async    : payment -> Kafka -> booking confirmation, and the customer's notifications
 *   + negative checks: a second customer can't book the same seats, forged webhook rejected,
 *     internal APIs not reachable through the gateway.
 *
 * Requirements: all services running (local or Docker Compose), payment.gateway=fake, Node 18+.
 *
 * Usage:
 *   GATEWAY_URL=http://localhost:8080 ADMIN_EMAIL=... ADMIN_PASSWORD=... node scripts/e2e/booking-flow.mjs
 *
 * ADMIN_* must be an existing SYSTEM_ADMIN account (admins can't self-register by design).
 * ADMIN_EMAIL may be the account's email or its username.
 */

const GATEWAY = process.env.GATEWAY_URL ?? 'http://localhost:8080';
const ADMIN_EMAIL = process.env.ADMIN_EMAIL;
const ADMIN_PASSWORD = process.env.ADMIN_PASSWORD;
if (!ADMIN_EMAIL || !ADMIN_PASSWORD) {
  console.error('Set ADMIN_EMAIL and ADMIN_PASSWORD (an existing SYSTEM_ADMIN account).');
  process.exit(2);
}

const RUN = Date.now().toString(36).toUpperCase();
const LETTERS = 'ABCDEFGHJKLMNPQRSTUVWXYZ';
const rnd = (n, alphabet = LETTERS) => Array.from({ length: n }, () => alphabet[Math.floor(Math.random() * alphabet.length)]).join('');
const isoDate = (daysFromToday) => new Date(Date.now() + daysFromToday * 86_400_000).toISOString().slice(0, 10);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// Kafka flows are asynchronous: poll until the condition holds or time out.
async function eventually(load, isDone, { timeoutMs = 20_000, intervalMs = 500 } = {}) {
  const deadline = Date.now() + timeoutMs;
  let value = await load();
  while (!isDone(value) && Date.now() < deadline) {
    await sleep(intervalMs);
    value = await load();
  }
  return value;
}

let stepNo = 0;
async function step(name, fn) {
  stepNo += 1;
  const started = Date.now();
  try {
    const result = await fn();
    console.log(`  ✔ ${String(stepNo).padStart(2)}. ${name} (${Date.now() - started} ms)`);
    return result;
  } catch (error) {
    console.error(`  ✘ ${String(stepNo).padStart(2)}. ${name}\n      ${error.message}`);
    process.exit(1);
  }
}

function assert(condition, message) {
  if (!condition) throw new Error(`assertion failed: ${message}`);
}

/** Calls the gateway; throws unless the status is one of `expect`. Returns { status, body, headers }. */
async function api(method, path, { token, body, headers = {}, expect = [200, 201] } = {}) {
  const response = await fetch(GATEWAY + path, {
    method,
    headers: {
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...headers,
    },
    body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body),
  });
  const text = await response.text();
  let parsed = null;
  try { parsed = text ? JSON.parse(text) : null; } catch { parsed = text; }
  const expected = Array.isArray(expect) ? expect : [expect];
  if (!expected.includes(response.status)) {
    throw new Error(`${method} ${path} -> ${response.status} (expected ${expected.join('/')})\n      ${text.slice(0, 400)}`);
  }
  return { status: response.status, body: parsed, headers: response.headers };
}

const signup = async (role, label) => {
  const email = `${label}.${RUN.toLowerCase()}@airlinq.test`;
  const { body } = await api('POST', '/auth/signup', {
    body: { name: `E2E ${label}`, username: `${label}_${RUN.toLowerCase()}`, email, password: 'E2e-Pass-12345', phone: '+919800000001', role },
  });
  assert(body.token, 'signup returns a JWT');
  return { token: body.token, id: body.user.id, email };
};

console.log(`\nAirLinq end-to-end run ${RUN} against ${GATEWAY}\n`);

// ------------------------------------------------------------------ actors
const admin = await step('admin logs in', async () => {
  // ADMIN_EMAIL may hold an email or a username; login accepts either.
  const identity = ADMIN_EMAIL.includes('@') ? { email: ADMIN_EMAIL } : { username: ADMIN_EMAIL };
  const { body } = await api('POST', '/auth/login', { body: { ...identity, password: ADMIN_PASSWORD } });
  assert(body.user.role === 'SYSTEM_ADMIN', `admin role, got ${body.user.role}`);
  return { token: body.token };
});
const owner = await step('airline owner signs up', () => signup('AIRLINE_OWNER', 'owner'));
const customer = await step('customer signs up', () => signup('USER', 'customer'));
const rival = await step('second customer signs up', () => signup('USER', 'rival'));

// ------------------------------------------------------------------ admin: locations
const [origin, destination] = await step('admin creates 2 cities and 2 airports', async () => {
  const airports = [];
  for (const name of ['Origin', 'Destination']) {
    const code = rnd(3);
    const { body: city } = await api('POST', '/api/cities', {
      token: admin.token,
      body: { name: `E2E ${name} ${RUN}`, cityCode: code, countryName: 'India', countryCode: 'IN', timezone: 'Asia/Kolkata' },
    });
    const { body: airport } = await api('POST', '/api/airport', {
      token: admin.token,
      body: { name: `E2E ${name} Airport ${RUN}`, iataCode: rnd(3), icaoCode: `V${rnd(3)}`, cityId: city.id, timezone: 'Asia/Kolkata' },
    });
    airports.push(airport);
  }
  return airports;
});

// ------------------------------------------------------------------ owner: airline + fleet
const airline = await step('owner registers airline, admin approves it', async () => {
  // 2-letter airline codes are a small space; earlier runs may have taken this one
  let body;
  for (let attempt = 1; attempt <= 5; attempt++) {
    ({ body } = await api('POST', '/api/airline', {
      token: owner.token, expect: [201, 409],
      body: { name: `E2E Air ${RUN}`, code: rnd(2, LETTERS + '23456789'), icaoCode: rnd(3), contactEmail: owner.email, contactPhone: '+919800000002', countryCode: 'IN' },
    }));
    if (body.id) break;
  }
  assert(body.id, `airline created, got ${body.code}: ${body.message}`);
  await api('POST', `/api/airline/${body.id}/approve`, { token: admin.token, body: { reason: 'E2E: documents verified' } });
  const { body: approved } = await api('GET', '/api/airline/admin', { token: owner.token });
  assert(approved.status === 'APPROVED', `airline APPROVED, got ${approved.status}`);
  return approved;
});

const aircraft = await step('owner adds aircraft (8 business + 24 economy)', async () => {
  const { body } = await api('POST', '/api/aircraft', {
    token: owner.token,
    body: { registrationNumber: `VT-${rnd(4)}`, manufacturer: 'Airbus', model: 'A320-E2E',
            capacities: [{ cabinClass: 'BUSINESS', seatCount: 8 }, { cabinClass: 'ECONOMY', seatCount: 24 }] },
  });
  return body;
});

const flight = await step('owner creates flight route', async () => {
  const { body } = await api('POST', '/api/flight', {
    token: owner.token,
    body: { flightNumber: `${airline.code}${Math.floor(100 + Math.random() * 899)}`, originAirportId: origin.id,
            destinationAirportId: destination.id, defaultAircraftId: aircraft.id },
  });
  return body;
});

const travelDate = isoDate(20);
const instance = await step('owner creates schedule and generates flight instances', async () => {
  const { body: schedule } = await api('POST', '/api/schedule', {
    token: owner.token,
    body: { flightId: flight.id, aircraftId: aircraft.id, departureTime: '10:00:00', arrivalTime: '12:15:00', arrivalDayOffset: 0,
            operatingDays: ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'],
            validFrom: travelDate, validTo: isoDate(26) },
  });
  await api('POST', '/api/flight-instance', { token: owner.token, body: { scheduleId: schedule.id, fromDate: travelDate, toDate: isoDate(26) } });
  const { body: page } = await api('POST', '/api/flight-instance/search', {
    token: owner.token, body: { originAirportId: origin.id, destinationAirportId: destination.id, date: travelDate },
  });
  assert(page.content.length === 1, `one instance on ${travelDate}, got ${page.content.length}`);
  return page.content[0];
});

await step('owner creates seat map from layout and generates seats (idempotent)', async () => {
  await api('POST', '/api/seat-maps', {
    token: owner.token,
    body: { aircraftId: aircraft.id, name: `E2E map ${RUN}`, sections: [
      { cabinClass: 'BUSINESS', firstRow: 1, lastRow: 2, layout: 'AB-CD' },
      { cabinClass: 'ECONOMY', firstRow: 10, lastRow: 13, layout: 'ABC-DEF', extraLegroomRows: [10] },
    ] },
  });
  const { body: first } = await api('POST', '/api/seat-instances/generate', { token: owner.token, body: { flightInstanceId: instance.id } });
  const { body: again } = await api('POST', '/api/seat-instances/generate', { token: owner.token, body: { flightInstanceId: instance.id } });
  assert(first.created === 32, `32 seat instances, got ${first.created}`);
  assert(again.alreadyGenerated === true && again.created === 0, 'second generate is a no-op');
});

const fare = await step('owner publishes fares and a baggage policy', async () => {
  const { body: economy } = await api('POST', '/api/fares', {
    token: owner.token, body: { flightInstanceId: instance.id, cabinClass: 'ECONOMY', fareType: 'SAVER', baseFare: 4999.0, changeable: true },
  });
  await api('POST', '/api/fares', {
    token: owner.token, body: { flightInstanceId: instance.id, cabinClass: 'BUSINESS', fareType: 'FLEX', baseFare: 15999.0, refundable: true, changeable: true },
  });
  await api('POST', '/api/fares', {   // duplicate -> 409
    token: owner.token, body: { flightInstanceId: instance.id, cabinClass: 'ECONOMY', fareType: 'SAVER', baseFare: 1.0 }, expect: 409,
  });
  await api('PUT', `/api/fares/${economy.id}/baggage-policy`, {
    token: owner.token, body: { cabinBagPieces: 1, cabinBagMaxKg: 7, checkedBagPieces: 1, checkedBagMaxKg: 15, extraBagFee: 1500 },
  });
  return economy;
});

// ------------------------------------------------------------------ customer: search -> book -> pay
await step('customer searches flights and sees the lowest fare', async () => {
  const { body: page } = await api('POST', '/api/flight-instance/search', {
    token: customer.token, body: { originAirportId: origin.id, destinationAirportId: destination.id, date: travelDate },
  });
  assert(page.content.some((i) => i.id === instance.id), 'instance appears in search');
  const { body: lowest } = await api('GET', `/api/fares/lowest?flightInstanceIds=${instance.id}`, { token: customer.token });
  assert(lowest.length === 1 && lowest[0].fareId === fare.id, 'economy saver is the cheapest');
  console.log(`        lowest fare: INR ${lowest[0].pricePerPassenger} per passenger (dynamic pricing applied)`);
});

const seats = await step('customer opens the seat map and picks 2 economy seats', async () => {
  const { body } = await api('GET', `/api/seat-instances/flight-instance/${instance.id}?cabinClass=ECONOMY`, { token: customer.token });
  const free = body.filter((s) => s.status === 'AVAILABLE');
  assert(free.length === 24, `24 free economy seats, got ${free.length}`);
  return free.slice(0, 2);
});

const quote = await step('customer gets a binding price quote for 2 passengers', async () => {
  const { body } = await api('POST', '/api/pricing/quotes', { token: customer.token, body: { fareId: fare.id, passengerCount: 2 } });
  assert(body.passengerCount === 2 && Number(body.totalAmount) > 0, 'quote has a total');
  console.log(`        quote ${body.quoteId.slice(0, 8)}...: INR ${body.totalAmount} (x${body.appliedMultiplier} dynamic multiplier)`);
  return body;
});

const bookingBody = {
  quoteId: quote.quoteId, contactEmail: customer.email, contactPhone: '+919800000003',
  passengers: [
    { firstName: 'Asha', lastName: 'Rao', dateOfBirth: '1990-04-02', gender: 'FEMALE', seatInstanceId: seats[0].id },
    { firstName: 'Kiran', lastName: 'Rao', dateOfBirth: '2018-09-09', gender: 'MALE', seatInstanceId: seats[1].id },
  ],
};
const idempotencyKey = `e2e-${RUN}-checkout-1`;

const booking = await step('customer books (seats held, awaiting payment)', async () => {
  const { status, body } = await api('POST', '/api/bookings', { token: customer.token, body: bookingBody, headers: { 'Idempotency-Key': idempotencyKey } });
  assert(status === 201 && body.status === 'PAYMENT_PENDING', `201 PAYMENT_PENDING, got ${status} ${body.status}`);
  assert(String(body.totalAmount) === String(quote.totalAmount), 'booking charges exactly the quoted amount');
  assert(body.passengers.map((p) => p.passengerType).join() === 'ADULT,CHILD', 'passenger types derived from age');
  console.log(`        booking ${body.bookingRef}, pay by ${body.expiresAt}`);
  return body;
});

await step('double-click: same Idempotency-Key returns the same booking', async () => {
  const { status, body, headers } = await api('POST', '/api/bookings', { token: customer.token, body: bookingBody, headers: { 'Idempotency-Key': idempotencyKey } });
  assert(status === 200 && headers.get('idempotent-replayed') === 'true' && body.bookingRef === booking.bookingRef, 'replayed, not duplicated');
});

await step('a second customer cannot take the same seats', async () => {
  const { body: rivalQuote } = await api('POST', '/api/pricing/quotes', { token: rival.token, body: { fareId: fare.id, passengerCount: 2 } });
  const { body } = await api('POST', '/api/bookings', {
    token: rival.token, expect: 409, headers: { 'Idempotency-Key': `e2e-${RUN}-rival-1` },
    body: { ...bookingBody, quoteId: rivalQuote.quoteId, contactEmail: rival.email },
  });
  assert(body.code === 'SEATS_UNAVAILABLE', `SEATS_UNAVAILABLE, got ${body.code}`);
});

const payment = await step('customer pays: order -> checkout -> signature verified -> confirmed via Kafka', async () => {
  const { body: order } = await api('POST', '/api/payments/orders', { token: customer.token, body: { bookingRef: booking.bookingRef } });
  const { body: sameOrder } = await api('POST', '/api/payments/orders', { token: customer.token, body: { bookingRef: booking.bookingRef } });
  assert(order.gatewayOrderId === sameOrder.gatewayOrderId, 'one open order per booking');
  const { body: checkout } = await api('POST', `/api/payments/dev/checkout/${order.gatewayOrderId}`, { token: customer.token });
  await api('POST', '/api/payments/verify', {   // forged signature first
    token: customer.token, expect: 400, body: { ...checkout, razorpaySignature: '0'.repeat(64) },
  });
  const { body: verified } = await api('POST', '/api/payments/verify', { token: customer.token, body: checkout });
  assert(verified.status === 'CAPTURED', `CAPTURED, got ${verified.status}`);
  const started = Date.now();
  const settled = await eventually(
    async () => (await api('GET', `/api/payments/${verified.paymentRef}`, { token: customer.token })).body,
    (p) => p.bookingOutcome !== 'PENDING',
  );
  assert(settled.bookingOutcome === 'CONFIRMED', `booking CONFIRMED, got ${settled.bookingOutcome}`);
  console.log(`        payment ${verified.paymentRef}: INR ${verified.amount} captured, booking confirmed via Kafka in ${Date.now() - started} ms`);
  return settled;
});

await step('booking is CONFIRMED and both seats are BOOKED', async () => {
  const body = await eventually(
    async () => (await api('GET', `/api/bookings/${booking.bookingRef}`, { token: customer.token })).body,
    (b) => b.status === 'CONFIRMED',
  );
  assert(body.status === 'CONFIRMED', `CONFIRMED, got ${body.status}`);
  const { body: seatMap } = await api('GET', `/api/seat-instances/flight-instance/${instance.id}?cabinClass=ECONOMY`, { token: customer.token });
  const ours = seatMap.filter((s) => s.id === seats[0].id || s.id === seats[1].id).map((s) => s.status);
  assert(ours.join() === 'BOOKED,BOOKED', `seats BOOKED, got ${ours}`);
});

await step('customer cancels: seats freed, payment refunded', async () => {
  const { body } = await api('POST', `/api/bookings/${booking.bookingRef}/cancel`, { token: customer.token });
  assert(body.status === 'CANCELLED' && body.refundRequired, 'CANCELLED with refund');
  const { body: seatMap } = await api('GET', `/api/seat-instances/flight-instance/${instance.id}?cabinClass=ECONOMY`, { token: customer.token });
  assert(seatMap.filter((s) => s.status === 'AVAILABLE').length === 24, 'all 24 economy seats available again');
  const refunded = await eventually(
    async () => (await api('GET', `/api/payments/${payment.paymentRef}`, { token: customer.token })).body,
    (p) => p.status === 'REFUNDED',
  );
  assert(refunded.status === 'REFUNDED', `payment REFUNDED, got ${refunded.status}`);
});

await step('customer is notified: confirmed, cancelled, refunded (Kafka -> notification-service)', async () => {
  const expected = ['BOOKING_CONFIRMED', 'BOOKING_CANCELLED', 'PAYMENT_REFUNDED'];
  const typesFor = (list) => list.filter((n) => n.bookingRef === booking.bookingRef).map((n) => n.type);
  const mine = await eventually(
    async () => (await api('GET', '/api/notifications/my', { token: customer.token })).body,
    (list) => expected.every((t) => typesFor(list).includes(t)),
  );
  const types = typesFor(mine);
  assert(expected.every((t) => types.includes(t)), `notifications ${expected}, got ${types}`);
  assert(types.length === new Set(types).size, `no duplicate notifications, got ${types}`);
  const wrongRecipient = mine.filter((n) => n.bookingRef === booking.bookingRef && n.recipient !== customer.email);
  assert(wrongRecipient.length === 0, `all sent to ${customer.email}, got ${wrongRecipient.map((n) => `${n.type}->${n.recipient}`)}`);
  const { body: rivals } = await api('GET', '/api/notifications/my', { token: rival.token });
  assert(typesFor(rivals).length === 0, 'a customer only sees their own notifications');
  console.log(`        notifications: ${types.join(', ')}`);
});

// ------------------------------------------------------------------ security edges
await step('forged webhook is rejected; internal APIs are not exposed by the gateway', async () => {
  await api('POST', '/api/payments/webhook', {
    expect: 400, headers: { 'X-Razorpay-Signature': 'forged', 'X-Razorpay-Event-Id': `evt_${RUN}` },
    body: '{"event":"payment.captured","payload":{}}',
  });
  await api('POST', '/internal/seat-instances/release', { token: customer.token, expect: [401, 403, 404], body: { holdRef: 'X' } });
  await api('POST', '/internal/bookings/X/confirm', { token: customer.token, expect: [401, 403, 404], body: {} });
  await api('GET', '/api/bookings/my', { expect: 401 });   // no token
});

console.log(`\nAll ${stepNo} steps passed.\n`);
