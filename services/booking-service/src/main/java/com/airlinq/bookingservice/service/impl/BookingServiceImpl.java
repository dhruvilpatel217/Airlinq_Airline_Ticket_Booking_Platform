package com.airlinq.bookingservice.service.impl;

import com.airlinq.bookingservice.client.FlightClient;
import com.airlinq.bookingservice.client.PricingClient;
import com.airlinq.bookingservice.client.SeatClient;
import com.airlinq.bookingservice.client.dto.FlightInstanceResponse;
import com.airlinq.bookingservice.client.dto.QuoteResponse;
import com.airlinq.bookingservice.client.dto.SeatCommands;
import com.airlinq.bookingservice.client.dto.SeatInstanceResponse;
import com.airlinq.bookingservice.config.BookingProperties;
import com.airlinq.bookingservice.dto.request.CreateBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.BookingSummaryResponse;
import com.airlinq.bookingservice.dto.response.PageResponse;
import com.airlinq.bookingservice.entity.Booking;
import com.airlinq.bookingservice.entity.BookingPassenger;
import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.PassengerType;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import com.airlinq.bookingservice.exception.DownstreamConflictException;
import com.airlinq.bookingservice.exception.IdempotencyKeyMismatchException;
import com.airlinq.bookingservice.exception.RemoteServiceException;
import com.airlinq.bookingservice.exception.ResourceNotFoundException;
import com.airlinq.bookingservice.repository.BookingRepository;
import com.airlinq.bookingservice.service.BookingMapper;
import com.airlinq.bookingservice.service.BookingRefGenerator;
import com.airlinq.bookingservice.service.BookingService;
import com.airlinq.bookingservice.service.BookingStateStore;
import com.airlinq.bookingservice.service.PassengerRules;
import com.airlinq.bookingservice.service.RefundRequester;
import com.airlinq.bookingservice.service.RequestFingerprint;
import com.airlinq.bookingservice.service.SeatSync;
import com.airlinq.bookingservice.util.CurrentUser;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Orchestrated booking saga (booking-service is the orchestrator):
 *
 * <pre>
 *  1. replay?       same Idempotency-Key seen before -> return that booking, do nothing else
 *  2. validate      quote (pricing), flight (flight-ops), seats in cabin (seat-service)  - no DB tx open
 *  3. INITIATED     insert booking; the unique (user_id, idempotency_key) claims the key
 *  4. hold seats    seat-service, all-or-nothing
 *       ok           -> PAYMENT_PENDING (deadline = min(payment window, hold expiry))
 *       409          -> FAILED, nothing to undo (definitive "no")
 *       timeout/5xx  -> FAILED + compensate: release(bookingRef) (the hold may or may not exist)
 *  5. payment       -> BookingConfirmationService.confirm (called by payment-service)
 * </pre>
 *
 * A crash between steps 3 and 4 leaves an INITIATED booking; BookingMaintenanceJobs fails it
 * and releases its seats. Seat holds also expire on their own, so the worst case is self-healing.
 */
@Service
public class BookingServiceImpl implements BookingService {
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final int MAX_PAGE_SIZE = 50;

    private final BookingRepository repository;
    private final BookingStateStore stateStore;
    private final SeatSync seatSync;
    private final RefundRequester refundRequester;
    private final PricingClient pricingClient;
    private final FlightClient flightClient;
    private final SeatClient seatClient;
    private final BookingRefGenerator refGenerator;
    private final BookingProperties properties;
    private final CurrentUser currentUser;
    private final Clock clock;

    public BookingServiceImpl(BookingRepository repository, BookingStateStore stateStore, SeatSync seatSync,
                              RefundRequester refundRequester,
                              PricingClient pricingClient, FlightClient flightClient, SeatClient seatClient,
                              BookingRefGenerator refGenerator, BookingProperties properties,
                              CurrentUser currentUser, Clock clock) {
        this.repository = repository;
        this.stateStore = stateStore;
        this.seatSync = seatSync;
        this.refundRequester = refundRequester;
        this.pricingClient = pricingClient;
        this.flightClient = flightClient;
        this.seatClient = seatClient;
        this.refGenerator = refGenerator;
        this.properties = properties;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @Override
    public CreateResult create(String idempotencyKey, CreateBookingRequest request) {
        Long userId = currentUser.requireId();
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new IllegalArgumentException("INVALID_IDEMPOTENCY_KEY");
        }
        String fingerprint = RequestFingerprint.of(request);

        // 1. Replay of a request we have already accepted.
        Optional<Booking> previous = repository.findWithPassengersByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (previous.isPresent()) return replay(previous.get(), fingerprint);

        // 2. Validate against the other services (no transaction is open during these calls).
        List<CreateBookingRequest.Passenger> passengers = request.getPassengers();
        if (passengers.size() > properties.maxPassengers()) throw new IllegalArgumentException("TOO_MANY_PASSENGERS");
        List<Long> seatIds = passengers.stream().map(CreateBookingRequest.Passenger::getSeatInstanceId).toList();
        if (new HashSet<>(seatIds).size() != seatIds.size()) throw new IllegalArgumentException("DUPLICATE_SEAT_IN_REQUEST");

        QuoteResponse quote = pricingClient.getQuote(request.getQuoteId());
        Instant now = clock.instant();
        if (quote.isExpired() || !quote.getExpiresAt().isAfter(now)) throw new IllegalStateException("QUOTE_EXPIRED");
        if (quote.getPassengerCount() != passengers.size()) throw new IllegalArgumentException("PASSENGER_COUNT_DOES_NOT_MATCH_QUOTE");

        FlightInstanceResponse flight = flightClient.getFlightInstanceById(quote.getFlightInstanceId());
        if (!flight.isSellable()) throw new IllegalStateException("FLIGHT_INSTANCE_NOT_SELLABLE");
        if (!flight.getDepartureUtc().isAfter(now)) throw new IllegalStateException("FLIGHT_ALREADY_DEPARTED");

        LocalDate travelDate = flight.getDepartureUtc().atZone(ZoneOffset.UTC).toLocalDate();
        List<PassengerType> types = passengers.stream().map(p -> PassengerRules.classify(p.getDateOfBirth(), travelDate)).toList();
        PassengerRules.requireAdult(types);

        Map<Long, SeatInstanceResponse> seats = requireSeatsInCabin(flight.getId(), quote.getCabinClass(), seatIds);

        // 3. Persist INITIATED. This claims the idempotency key: a concurrent duplicate loses here.
        Booking booking;
        try {
            booking = insertInitiated(userId, idempotencyKey, fingerprint, request, quote, flight, types, seats);
        } catch (DuplicateSubmission duplicate) {
            return replay(duplicate.winner, fingerprint);
        }

        // 4. Hold the seats.
        try {
            SeatCommands.HoldResult hold = seatClient.hold(
                    new SeatCommands.Hold(flight.getId(), seatIds, booking.getBookingRef(), userId));
            Instant paymentDeadline = now.plus(properties.paymentWindow());
            if (hold.heldUntil() != null && hold.heldUntil().isBefore(paymentDeadline)) paymentDeadline = hold.heldUntil();
            stateStore.markPaymentPending(booking.getId(), paymentDeadline);
        } catch (DownstreamConflictException | IllegalArgumentException definitiveNo) {
            // seat-service said no; its hold is all-or-nothing, so nothing is held: no compensation.
            stateStore.markFailed(booking.getId(), EnumSet.of(BookingStatus.INITIATED), definitiveNo.getMessage(),
                    false, SeatSyncAction.NONE);
            throw definitiveNo;
        } catch (RuntimeException unknownOutcome) {
            // Timeout / 5xx: the hold may have succeeded. Record the intent to release FIRST, then try.
            stateStore.markFailed(booking.getId(), EnumSet.of(BookingStatus.INITIATED), "SEAT_HOLD_FAILED",
                    false, SeatSyncAction.RELEASE);
            seatSync.execute(booking.getId(), booking.getBookingRef(), SeatSyncAction.RELEASE);
            throw new RemoteServiceException("SEAT_SERVICE_UNAVAILABLE", "seat-service");
        }
        return new CreateResult(true, load(booking.getId()));
    }

    @Override
    public BookingResponse getByRef(String bookingRef) {
        return BookingMapper.toResponse(ownBooking(bookingRef));
    }

    @Override
    public PageResponse<BookingSummaryResponse> getMyBookings(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) throw new IllegalArgumentException("INVALID_PAGE_REQUEST");
        Page<Booking> bookings = repository.findByUserId(currentUser.requireId(),
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt")));
        return PageResponse.<BookingSummaryResponse>builder()
                .content(bookings.map(BookingMapper::toSummary).getContent())
                .page(bookings.getNumber()).size(bookings.getSize()).totalElements(bookings.getTotalElements())
                .totalPages(bookings.getTotalPages()).last(bookings.isLast()).build();
    }

    /**
     * Status change and "seats still to free" are written in ONE update, then seat-service is
     * called. If that call fails, the flag stays set and the maintenance job retries it.
     */
    @Override
    public BookingResponse cancel(String bookingRef) {
        Booking booking = ownBooking(bookingRef);
        switch (booking.getStatus()) {
            case CANCELLED -> {
                return BookingMapper.toResponse(booking); // idempotent
            }
            case INITIATED, PAYMENT_PENDING -> {
                if (!stateStore.markCancelled(booking.getId(), EnumSet.of(BookingStatus.INITIATED, BookingStatus.PAYMENT_PENDING),
                        false, SeatSyncAction.RELEASE)) {
                    throw new IllegalStateException("BOOKING_CHANGED_CONCURRENTLY");
                }
                seatSync.execute(booking.getId(), booking.getBookingRef(), SeatSyncAction.RELEASE);
            }
            case CONFIRMED -> {
                if (!clock.instant().isBefore(booking.getDepartureUtc().minus(properties.cancellationCutoff()))) {
                    throw new IllegalStateException("CANCELLATION_WINDOW_CLOSED");
                }
                if (!stateStore.markCancelled(booking.getId(), EnumSet.of(BookingStatus.CONFIRMED), true, SeatSyncAction.CANCEL)) {
                    throw new IllegalStateException("BOOKING_CHANGED_CONCURRENTLY");
                }
                seatSync.execute(booking.getId(), booking.getBookingRef(), SeatSyncAction.CANCEL);
                refundRequester.request(booking.getId(), booking.getBookingRef(), booking.getPaymentId());
            }
            default -> throw new IllegalStateException("BOOKING_NOT_CANCELLABLE");
        }
        return load(booking.getId());
    }

    // ---------------------------------------------------------------- helpers

    private CreateResult replay(Booking existing, String fingerprint) {
        if (!existing.getRequestHash().equals(fingerprint)) throw new IdempotencyKeyMismatchException();
        return new CreateResult(false, BookingMapper.toResponse(existing));
    }

    /** Fail fast with a precise error; the hold itself is still the authority on availability. */
    private Map<Long, SeatInstanceResponse> requireSeatsInCabin(Long flightInstanceId, String cabinClass, List<Long> seatIds) {
        Map<Long, SeatInstanceResponse> cabinSeats = seatClient.getSeats(flightInstanceId, cabinClass).stream()
                .collect(Collectors.toMap(SeatInstanceResponse::id, Function.identity()));
        Map<String, String> unavailable = new LinkedHashMap<>();
        for (Long id : seatIds) {
            SeatInstanceResponse seat = cabinSeats.get(id);
            if (seat == null) throw new IllegalArgumentException("SEAT_NOT_IN_QUOTED_CABIN");
            if (!"AVAILABLE".equalsIgnoreCase(seat.status())) unavailable.put(String.valueOf(id), seat.seatNumber() + ":" + seat.status());
        }
        if (!unavailable.isEmpty()) throw new DownstreamConflictException("SEATS_UNAVAILABLE", unavailable);
        return cabinSeats;
    }

    private Booking insertInitiated(Long userId, String key, String fingerprint, CreateBookingRequest request,
                                    QuoteResponse quote, FlightInstanceResponse flight, List<PassengerType> types,
                                    Map<Long, SeatInstanceResponse> seats) {
        for (int attempt = 0; attempt < 3; attempt++) {
            Booking booking = new Booking();
            booking.setBookingRef(refGenerator.next());
            booking.setUserId(userId);
            booking.setIdempotencyKey(key);
            booking.setRequestHash(fingerprint);
            booking.setFlightInstanceId(flight.getId());
            booking.setAirlineId(flight.getAirlineId());
            booking.setFlightNumber(quote.getFlightNumber());
            booking.setDepartureUtc(flight.getDepartureUtc());
            booking.setCabinClass(quote.getCabinClass());
            booking.setFareType(quote.getFareType());
            booking.setFareId(quote.getFareId());
            booking.setQuoteId(quote.getQuoteId());
            booking.setCurrency(quote.getCurrency());
            booking.setTotalAmount(quote.getTotalAmount());
            booking.setPassengerCount(request.getPassengers().size());
            booking.setContactEmail(request.getContactEmail().trim().toLowerCase());
            booking.setContactPhone(request.getContactPhone().trim());
            booking.setCreatedAt(clock.instant());
            for (int i = 0; i < request.getPassengers().size(); i++) {
                CreateBookingRequest.Passenger p = request.getPassengers().get(i);
                BookingPassenger passenger = new BookingPassenger();
                passenger.setFirstName(p.getFirstName().trim());
                passenger.setLastName(p.getLastName().trim());
                passenger.setDateOfBirth(p.getDateOfBirth());
                passenger.setGender(p.getGender());
                passenger.setPassengerType(types.get(i));
                passenger.setSeatInstanceId(p.getSeatInstanceId());
                passenger.setSeatNumber(seats.get(p.getSeatInstanceId()).seatNumber());
                booking.addPassenger(passenger);
            }
            try {
                return repository.saveAndFlush(booking);
            } catch (DataIntegrityViolationException violation) {
                // Either a concurrent duplicate claimed the idempotency key (InnoDB made us wait for
                // its commit, so it is visible now), or the random booking ref collided: retry.
                Optional<Booking> winner = repository.findWithPassengersByUserIdAndIdempotencyKey(userId, key);
                if (winner.isPresent()) throw new DuplicateSubmission(winner.get());
            }
        }
        throw new IllegalStateException("BOOKING_REF_GENERATION_FAILED");
    }

    private Booking ownBooking(String bookingRef) {
        Long userId = currentUser.requireId();
        return repository.findWithPassengersByBookingRef(bookingRef)
                .filter(booking -> booking.getUserId().equals(userId) || currentUser.isAdmin())
                .orElseThrow(() -> new ResourceNotFoundException("BOOKING_NOT_FOUND"));
    }

    private BookingResponse load(Long id) {
        return repository.findWithPassengersById(id).map(BookingMapper::toResponse)
                .orElseThrow(() -> new ResourceNotFoundException("BOOKING_NOT_FOUND"));
    }

    private static final class DuplicateSubmission extends RuntimeException {
        private final transient Booking winner;

        private DuplicateSubmission(Booking winner) {
            super(null, null, false, false);
            this.winner = winner;
        }
    }
}
