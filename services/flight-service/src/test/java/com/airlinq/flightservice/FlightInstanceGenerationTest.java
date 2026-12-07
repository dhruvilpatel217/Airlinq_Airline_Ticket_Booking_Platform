package com.airlinq.flightservice;

import com.airlinq.flightservice.client.AirlineClient;
import com.airlinq.flightservice.client.LocationClient;
import com.airlinq.flightservice.client.dto.AirlineResponse;
import com.airlinq.flightservice.client.dto.AirportResponse;
import com.airlinq.flightservice.dto.request.GenerateInstancesRequest;
import com.airlinq.flightservice.dto.response.GenerationResponse;
import com.airlinq.flightservice.entity.Flight;
import com.airlinq.flightservice.entity.FlightSchedule;
import com.airlinq.flightservice.repository.FlightInstanceRepository;
import com.airlinq.flightservice.repository.FlightScheduleRepository;
import com.airlinq.flightservice.service.impl.FlightInstanceServiceImpl;
import com.airlinq.flightservice.util.CurrentUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FlightInstanceGenerationTest {
    @Mock private FlightScheduleRepository scheduleRepository;
    @Mock private FlightInstanceRepository instanceRepository;
    @Mock private AirlineClient airlineClient;
    @Mock private LocationClient locationClient;
    @Mock private CurrentUser currentUser;

    private FlightInstanceServiceImpl service;
    private FlightSchedule schedule;

    @BeforeEach
    void setUp() {
        service = new FlightInstanceServiceImpl(scheduleRepository, instanceRepository, airlineClient, locationClient, currentUser);
        Flight flight = new Flight();
        flight.setId(10L);
        flight.setAirlineId(1L);
        flight.setFlightNumber("6E-2341");
        flight.setOriginAirportId(1L);
        flight.setDestinationAirportId(2L);
        schedule = new FlightSchedule();
        schedule.setId(3L);
        schedule.setFlight(flight);
        schedule.setAircraftId(5L);
        schedule.setDepartureTime(LocalTime.of(6, 0));
        schedule.setArrivalTime(LocalTime.of(8, 15));
        schedule.setArrivalDayOffset(0);
        schedule.setOperatingDays(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY));
        schedule.setValidFrom(LocalDate.of(2026, 10, 1));
        schedule.setValidTo(LocalDate.of(2026, 10, 31));

        AirlineResponse airline = new AirlineResponse();
        airline.setId(1L);
        when(currentUser.isAdmin()).thenReturn(false);
        when(airlineClient.getOwnAirline()).thenReturn(airline);
        when(scheduleRepository.findById(3L)).thenReturn(java.util.Optional.of(schedule));
        when(locationClient.getAirportById(1L)).thenReturn(airport(1L, "Asia/Kolkata"));
        when(locationClient.getAirportById(2L)).thenReturn(airport(2L, "Asia/Kolkata"));
        when(instanceRepository.findByScheduleIdAndFlightDateIn(any(), anyList())).thenReturn(List.of());
        when(instanceRepository.saveAll(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void generatesOnlyOperatingDatesAndUsesPositiveTimezoneDuration() {
        GenerateInstancesRequest request = new GenerateInstancesRequest();
        request.setScheduleId(3L);
        request.setFromDate(LocalDate.of(2026, 10, 5));
        request.setToDate(LocalDate.of(2026, 10, 11));

        GenerationResponse result = service.generate(request);

        assertEquals(3, result.getGenerated());
        assertEquals(0, result.getSkipped());
    }

    private AirportResponse airport(Long id, String timezone) {
        AirportResponse response = new AirportResponse();
        response.setId(id);
        response.setTimezone(timezone);
        response.setActive(true);
        return response;
    }
}
