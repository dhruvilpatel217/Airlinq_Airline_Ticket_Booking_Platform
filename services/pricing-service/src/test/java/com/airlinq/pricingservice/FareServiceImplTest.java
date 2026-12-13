package com.airlinq.pricingservice;

import com.airlinq.pricingservice.client.AirlineClient;
import com.airlinq.pricingservice.client.FlightClient;
import com.airlinq.pricingservice.client.dto.AircraftResponse;
import com.airlinq.pricingservice.client.dto.AirlineResponse;
import com.airlinq.pricingservice.client.dto.FlightInstanceResponse;
import com.airlinq.pricingservice.dto.request.CreateFareRequest;
import com.airlinq.pricingservice.dto.request.UpdateFareRequest;
import com.airlinq.pricingservice.entity.Fare;
import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.enums.FareStatus;
import com.airlinq.pricingservice.enums.FareType;
import com.airlinq.pricingservice.exception.DuplicateResourceException;
import com.airlinq.pricingservice.exception.StaleFareVersionException;
import com.airlinq.pricingservice.pricing.NoOpLoadFactorProvider;
import com.airlinq.pricingservice.repository.FareRepository;
import com.airlinq.pricingservice.service.AirlineOwnership;
import com.airlinq.pricingservice.service.FarePricer;
import com.airlinq.pricingservice.service.impl.FareServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;

import static com.airlinq.pricingservice.TestFixtures.CLOCK;
import static com.airlinq.pricingservice.TestFixtures.daysFromNow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FareServiceImplTest {
    private static final long OWNER_AIRLINE = 7L;

    @Mock private FareRepository fareRepository;
    @Mock private AirlineOwnership ownership;
    @Mock private AirlineClient airlineClient;
    @Mock private FlightClient flightClient;
    @Mock private TransactionTemplate transactionTemplate;

    private FareServiceImpl service;

    @BeforeEach
    void setUp() {
        when(transactionTemplate.execute(any())).thenAnswer(call -> call.<TransactionCallback<?>>getArgument(0).doInTransaction(null));

        FarePricer pricer = new FarePricer(TestFixtures.engine(), new NoOpLoadFactorProvider());
        service = new FareServiceImpl(fareRepository, ownership, airlineClient, flightClient, pricer, transactionTemplate, CLOCK);

        AirlineResponse airline = new AirlineResponse();
        airline.setId(OWNER_AIRLINE);
        airline.setStatus("APPROVED");
        when(ownership.ownerAirline()).thenReturn(airline);
        when(ownership.approvedOwnerAirline()).thenReturn(airline);
    }

    @Test
    void updateWithStaleVersionIsRejectedAndNothingIsWritten() {
        Fare stored = TestFixtures.fare(10L, OWNER_AIRLINE, "5000.00", CabinClass.ECONOMY, daysFromNow(40), 3L);
        when(ownership.ownedFare(10L, OWNER_AIRLINE)).thenReturn(stored);

        UpdateFareRequest request = updateRequest(2L, "5500.00");

        assertThrows(StaleFareVersionException.class, () -> service.update(10L, request));
        verify(fareRepository, never()).saveAndFlush(any());
        assertEquals(new BigDecimal("5000.00"), stored.getBaseFare());
    }

    @Test
    void updateWithCurrentVersionIsApplied() {
        Fare stored = TestFixtures.fare(10L, OWNER_AIRLINE, "5000.00", CabinClass.ECONOMY, daysFromNow(40), 3L);
        when(ownership.ownedFare(10L, OWNER_AIRLINE)).thenReturn(stored);
        when(fareRepository.saveAndFlush(stored)).thenReturn(stored);

        var response = service.update(10L, updateRequest(3L, "5500.00"));

        assertEquals(new BigDecimal("5500.00"), response.getBaseFare());
        verify(fareRepository).saveAndFlush(stored);
    }

    @Test
    void cannotPriceAnotherAirlinesFlight() {
        when(flightClient.getFlightInstanceById(500L)).thenReturn(instance(99L));

        assertThrows(AccessDeniedException.class, () -> service.create(createRequest(CabinClass.ECONOMY)));
        verify(fareRepository, never()).saveAndFlush(any());
    }

    @Test
    void cannotSellACabinTheAircraftDoesNotHave() {
        when(flightClient.getFlightInstanceById(500L)).thenReturn(instance(OWNER_AIRLINE));
        when(airlineClient.getAircraftById(300L)).thenReturn(aircraftWithEconomyOnly());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.create(createRequest(CabinClass.BUSINESS)));
        assertEquals("CABIN_CLASS_NOT_ON_AIRCRAFT", error.getMessage());
    }

    @Test
    void concurrentDuplicateCreateIsReportedAsConflict() {
        when(flightClient.getFlightInstanceById(500L)).thenReturn(instance(OWNER_AIRLINE));
        when(airlineClient.getAircraftById(300L)).thenReturn(aircraftWithEconomyOnly());
        when(fareRepository.existsByFlightInstanceIdAndCabinClassAndFareType(any(), any(), any())).thenReturn(false);
        when(fareRepository.saveAndFlush(any(Fare.class))).thenThrow(new DataIntegrityViolationException("uk_fare_instance_cabin_type"));

        DuplicateResourceException error = assertThrows(DuplicateResourceException.class,
                () -> service.create(createRequest(CabinClass.ECONOMY)));
        assertEquals("FARE_ALREADY_EXISTS", error.getMessage());
    }

    private static UpdateFareRequest updateRequest(long version, String baseFare) {
        UpdateFareRequest request = new UpdateFareRequest();
        request.setVersion(version);
        request.setBaseFare(new BigDecimal(baseFare));
        request.setStatus(FareStatus.ACTIVE);
        return request;
    }

    private static CreateFareRequest createRequest(CabinClass cabin) {
        CreateFareRequest request = new CreateFareRequest();
        request.setFlightInstanceId(500L);
        request.setCabinClass(cabin);
        request.setFareType(FareType.SAVER);
        request.setBaseFare(new BigDecimal("4999.00"));
        return request;
    }

    private static FlightInstanceResponse instance(long airlineId) {
        FlightInstanceResponse instance = new FlightInstanceResponse();
        instance.setId(500L);
        instance.setFlightNumber("AQ101");
        instance.setAirlineId(airlineId);
        instance.setAircraftId(300L);
        instance.setDepartureUtc(daysFromNow(30));
        instance.setStatus("SCHEDULED");
        return instance;
    }

    private static AircraftResponse aircraftWithEconomyOnly() {
        AircraftResponse.Capacity economy = new AircraftResponse.Capacity();
        economy.setCabinClass("ECONOMY");
        economy.setSeatCount(180);
        AircraftResponse aircraft = new AircraftResponse();
        aircraft.setId(300L);
        aircraft.setCapacities(List.of(economy));
        return aircraft;
    }
}
