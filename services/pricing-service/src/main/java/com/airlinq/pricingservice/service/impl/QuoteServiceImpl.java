package com.airlinq.pricingservice.service.impl;

import com.airlinq.pricingservice.client.FlightClient;
import com.airlinq.pricingservice.client.dto.FlightInstanceResponse;
import com.airlinq.pricingservice.config.PricingProperties;
import com.airlinq.pricingservice.dto.request.CreateQuoteRequest;
import com.airlinq.pricingservice.dto.response.QuoteResponse;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.entity.PriceQuote;
import com.airlinq.pricingservice.entity.QuoteLine;
import com.airlinq.pricingservice.exception.ResourceNotFoundException;
import com.airlinq.pricingservice.pricing.PriceBreakdown;
import com.airlinq.pricingservice.pricing.PriceLine;
import com.airlinq.pricingservice.repository.FareRepository;
import com.airlinq.pricingservice.repository.PriceQuoteRepository;
import com.airlinq.pricingservice.service.FarePricer;
import com.airlinq.pricingservice.service.QuoteService;
import com.airlinq.pricingservice.util.CurrentUser;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Quotes are the only binding prices in the system.
 *
 * Display prices (FareResponse.currentPrice) use the denormalised departure time and may be
 * slightly stale. A quote is about to become money, so it re-reads the flight instance live:
 * a cancelled or rescheduled flight must never be quoted on stale data.
 */
@Service
public class QuoteServiceImpl implements QuoteService {
    private final FareRepository fareRepository;
    private final PriceQuoteRepository quoteRepository;
    private final FlightClient flightClient;
    private final FarePricer farePricer;
    private final PricingProperties properties;
    private final CurrentUser currentUser;
    private final Clock clock;

    public QuoteServiceImpl(FareRepository fareRepository, PriceQuoteRepository quoteRepository,
                            FlightClient flightClient, FarePricer farePricer, PricingProperties properties,
                            CurrentUser currentUser, Clock clock) {
        this.fareRepository = fareRepository;
        this.quoteRepository = quoteRepository;
        this.flightClient = flightClient;
        this.farePricer = farePricer;
        this.properties = properties;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @Override
    public QuoteResponse create(CreateQuoteRequest request) {
        Long userId = currentUser.requireId();
        if (request.getPassengerCount() > properties.maxPassengersPerQuote()) {
            throw new IllegalArgumentException("TOO_MANY_PASSENGERS");
        }
        Fare fare = fareRepository.findById(request.getFareId())
                .orElseThrow(() -> new ResourceNotFoundException("FARE_NOT_FOUND"));

        FlightInstanceResponse instance = flightClient.getFlightInstanceById(fare.getFlightInstanceId());
        Instant now = clock.instant();
        if (!instance.isSellable()) throw new IllegalStateException("FLIGHT_INSTANCE_NOT_SELLABLE");
        if (!instance.getDepartureUtc().isAfter(now)) throw new IllegalStateException("FLIGHT_ALREADY_DEPARTED");
        if (!fare.isOnSaleAt(now)) throw new IllegalStateException("FARE_NOT_ON_SALE");

        PriceBreakdown price = farePricer.price(fare, instance.getDepartureUtc(), now);

        PriceQuote quote = new PriceQuote();
        quote.setQuoteRef(UUID.randomUUID().toString());
        quote.setUserId(userId);
        quote.setFareId(fare.getId());
        quote.setFareVersion(fare.getVersion());
        quote.setFlightInstanceId(fare.getFlightInstanceId());
        quote.setFlightNumber(fare.getFlightNumber());
        quote.setCabinClass(fare.getCabinClass());
        quote.setFareType(fare.getFareType());
        quote.setCurrency(fare.getCurrency());
        quote.setPassengerCount(request.getPassengerCount());
        quote.setAppliedMultiplier(price.appliedMultiplier());
        quote.setPerPassengerTotal(price.total());
        quote.setTotalAmount(price.total().multiply(BigDecimal.valueOf(request.getPassengerCount())));
        price.lines().forEach(line -> quote.getLines()
                .add(new QuoteLine(line.type(), line.code(), line.description(), line.amount())));
        quote.setCreatedAt(now);
        quote.setExpiresAt(now.plus(properties.quoteTtl()));
        return toResponse(quoteRepository.save(quote), now);
    }

    /**
     * Read by the customer, and later by booking-service on the customer behalf (headers forwarded).
     * Someone else's quote returns 404, not 403, so quote ids cannot be probed.
     */
    @Override
    public QuoteResponse getByQuoteId(String quoteId) {
        Long userId = currentUser.requireId();
        PriceQuote quote = quoteRepository.findByQuoteRef(quoteId)
                .filter(found -> found.getUserId().equals(userId) || currentUser.isAdmin())
                .orElseThrow(() -> new ResourceNotFoundException("QUOTE_NOT_FOUND"));
        return toResponse(quote, clock.instant());
    }

    private static QuoteResponse toResponse(PriceQuote quote, Instant now) {
        return QuoteResponse.builder()
                .quoteId(quote.getQuoteRef()).fareId(quote.getFareId()).fareVersion(quote.getFareVersion())
                .flightInstanceId(quote.getFlightInstanceId()).flightNumber(quote.getFlightNumber())
                .cabinClass(quote.getCabinClass()).fareType(quote.getFareType()).currency(quote.getCurrency())
                .passengerCount(quote.getPassengerCount()).appliedMultiplier(quote.getAppliedMultiplier())
                .lines(quote.getLines().stream()
                        .map(line -> new PriceLine(line.getType(), line.getCode(), line.getDescription(), line.getAmount()))
                        .toList())
                .perPassengerTotal(quote.getPerPassengerTotal()).totalAmount(quote.getTotalAmount())
                .createdAt(quote.getCreatedAt()).expiresAt(quote.getExpiresAt())
                .expired(quote.isExpiredAt(now)).build();
    }
}
