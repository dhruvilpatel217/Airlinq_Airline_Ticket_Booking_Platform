package com.airlinq.pricingservice;

import com.airlinq.pricingservice.client.FlightClient;
import com.airlinq.pricingservice.client.dto.FlightInstanceResponse;
import com.airlinq.pricingservice.dto.request.CreateQuoteRequest;
import com.airlinq.pricingservice.dto.response.QuoteResponse;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.entity.PriceQuote;
import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.exception.ResourceNotFoundException;
import com.airlinq.pricingservice.pricing.NoOpLoadFactorProvider;
import com.airlinq.pricingservice.pricing.PriceLine;
import com.airlinq.pricingservice.repository.FareRepository;
import com.airlinq.pricingservice.repository.PriceQuoteRepository;
import com.airlinq.pricingservice.service.FarePricer;
import com.airlinq.pricingservice.service.impl.QuoteServiceImpl;
import com.airlinq.pricingservice.util.CurrentUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static com.airlinq.pricingservice.TestFixtures.NOW;
import static com.airlinq.pricingservice.TestFixtures.daysFromNow;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class QuoteServiceImplTest {
    private static final long CUSTOMER = 42L;

    private FareRepository fareRepository;
    private PriceQuoteRepository quoteRepository;
    private FlightClient flightClient;
    private CurrentUser currentUser;
    private QuoteServiceImpl service;

    @BeforeEach
    void setUp() {
        fareRepository = mock(FareRepository.class);
        quoteRepository = mock(PriceQuoteRepository.class);
        flightClient = mock(FlightClient.class);
        currentUser = mock(CurrentUser.class);
        when(currentUser.requireId()).thenReturn(CUSTOMER);
        when(quoteRepository.save(any(PriceQuote.class))).thenAnswer(call -> call.getArgument(0));

        FarePricer pricer = new FarePricer(TestFixtures.engine(), new NoOpLoadFactorProvider());
        service = new QuoteServiceImpl(fareRepository, quoteRepository, flightClient, pricer,
                TestFixtures.PROPERTIES, currentUser, TestFixtures.CLOCK);
    }

    @Test
    void quoteFreezesPriceForAllPassengersWithExpiry() {
        Fare fare = TestFixtures.fare(10L, 7L, "5000.00", CabinClass.ECONOMY, daysFromNow(90), 4L);
        when(fareRepository.findById(10L)).thenReturn(Optional.of(fare));
        when(flightClient.getFlightInstanceById(500L)).thenReturn(liveInstance("SCHEDULED", daysFromNow(90)));

        QuoteResponse quote = service.create(request(10L, 3));

        assertEquals(new BigDecimal("4875.00"), quote.getPerPassengerTotal());
        assertEquals(new BigDecimal("14625.00"), quote.getTotalAmount());
        assertEquals(4L, quote.getFareVersion());                      // which fare version was priced
        assertEquals(NOW.plus(Duration.ofMinutes(15)), quote.getExpiresAt());
        assertFalse(quote.isExpired());
        BigDecimal linesTotal = quote.getLines().stream().map(PriceLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(quote.getPerPassengerTotal(), linesTotal);
    }

    @Test
    void quoteUsesLiveDepartureNotTheStoredCopy() {
        // Stored copy says 90 days away, but the flight was moved to 3 days away: last-minute price applies.
        Fare fare = TestFixtures.fare(10L, 7L, "5000.00", CabinClass.ECONOMY, daysFromNow(90), 1L);
        when(fareRepository.findById(10L)).thenReturn(Optional.of(fare));
        when(flightClient.getFlightInstanceById(500L)).thenReturn(liveInstance("DELAYED", daysFromNow(3)));

        QuoteResponse quote = service.create(request(10L, 1));

        assertEquals(new BigDecimal("1.5000"), quote.getAppliedMultiplier());
    }

    @Test
    void cancelledFlightCannotBeQuoted() {
        Fare fare = TestFixtures.fare(10L, 7L, "5000.00", CabinClass.ECONOMY, daysFromNow(90), 1L);
        when(fareRepository.findById(10L)).thenReturn(Optional.of(fare));
        when(flightClient.getFlightInstanceById(500L)).thenReturn(liveInstance("CANCELLED", daysFromNow(90)));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.create(request(10L, 1)));
        assertEquals("FLIGHT_INSTANCE_NOT_SELLABLE", error.getMessage());
        verify(quoteRepository, never()).save(any());
    }

    @Test
    void tooManyPassengersIsRejectedBeforeAnyLookup() {
        assertThrows(IllegalArgumentException.class, () -> service.create(request(10L, 10)));
        verifyNoInteractions(fareRepository, flightClient);
    }

    @Test
    void anotherUsersQuoteLooksLikeItDoesNotExist() {
        PriceQuote someoneElses = new PriceQuote();
        someoneElses.setQuoteRef("q-1");
        someoneElses.setUserId(999L);
        when(quoteRepository.findByQuoteRef("q-1")).thenReturn(Optional.of(someoneElses));

        assertThrows(ResourceNotFoundException.class, () -> service.getByQuoteId("q-1"));
    }

    private static CreateQuoteRequest request(long fareId, int passengers) {
        CreateQuoteRequest request = new CreateQuoteRequest();
        request.setFareId(fareId);
        request.setPassengerCount(passengers);
        return request;
    }

    private static FlightInstanceResponse liveInstance(String status, Instant departure) {
        FlightInstanceResponse instance = new FlightInstanceResponse();
        instance.setId(500L);
        instance.setStatus(status);
        instance.setDepartureUtc(departure);
        return instance;
    }
}
