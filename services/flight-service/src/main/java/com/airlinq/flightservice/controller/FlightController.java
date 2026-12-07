package com.airlinq.flightservice.controller;

import com.airlinq.flightservice.dto.request.CreateFlightRequest;
import com.airlinq.flightservice.dto.request.FlightStatusRequest;
import com.airlinq.flightservice.dto.request.UpdateFlightRequest;
import com.airlinq.flightservice.dto.response.FlightResponse;
import com.airlinq.flightservice.service.FlightService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/flight")
public class FlightController {
    private final FlightService flightService;
    public FlightController(FlightService flightService) { this.flightService = flightService; }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public FlightResponse create(@Valid @RequestBody CreateFlightRequest request) { return flightService.create(request); }

    @GetMapping("/airline")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public List<FlightResponse> getOwnFlights() { return flightService.getOwnFlights(); }

    @PostMapping("/status/{id}")
    @PreAuthorize("hasAnyRole('AIRLINE_OWNER', 'SYSTEM_ADMIN')")
    public FlightResponse changeStatus(@PathVariable Long id, @Valid @RequestBody FlightStatusRequest request) { return flightService.changeStatus(id, request); }

    @GetMapping("/{id}")
    public FlightResponse getById(@PathVariable Long id) { return flightService.getById(id); }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public FlightResponse update(@PathVariable Long id, @Valid @RequestBody UpdateFlightRequest request) { return flightService.update(id, request); }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) { flightService.delete(id); }
}
