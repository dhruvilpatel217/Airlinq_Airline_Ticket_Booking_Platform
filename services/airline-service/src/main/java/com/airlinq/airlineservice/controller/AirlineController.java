package com.airlinq.airlineservice.controller;

import com.airlinq.airlineservice.dto.request.CreateAirlineRequest;
import com.airlinq.airlineservice.dto.request.StatusUpdateRequest;
import com.airlinq.airlineservice.dto.request.UpdateAirlineRequest;
import com.airlinq.airlineservice.dto.response.AirlineResponse;
import com.airlinq.airlineservice.dto.response.AirlineSummaryResponse;
import com.airlinq.airlineservice.service.AirlineService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/airline")
public class AirlineController {

    private final AirlineService airlineService;

    public AirlineController(AirlineService airlineService) {
        this.airlineService = airlineService;
    }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public AirlineResponse create(@Valid @RequestBody CreateAirlineRequest request) {
        return airlineService.create(request);
    }

    @GetMapping("/admin")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public AirlineResponse getOwnAirline() {
        return airlineService.getOwnAirline();
    }

    @GetMapping("/all")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public List<AirlineSummaryResponse> getAllForAdmin() {
        return airlineService.getAllForAdmin();
    }

    @GetMapping("/dropdown")
    public List<AirlineSummaryResponse> getApprovedDropdown() {
        return airlineService.getApprovedDropdown();
    }

    @GetMapping("/{id}")
    public AirlineResponse getById(@PathVariable Long id) {
        return airlineService.getById(id);
    }

    @PutMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public AirlineResponse update(@Valid @RequestBody UpdateAirlineRequest request) {
        return airlineService.update(request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        airlineService.delete(id);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public AirlineResponse approve(@PathVariable Long id, @Valid @RequestBody StatusUpdateRequest request) {
        return airlineService.approve(id, request);
    }

    @PostMapping("/{id}/suspend")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public AirlineResponse suspend(@PathVariable Long id, @Valid @RequestBody StatusUpdateRequest request) {
        return airlineService.suspend(id, request);
    }

    @PostMapping("/{id}/ban")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public AirlineResponse ban(@PathVariable Long id, @Valid @RequestBody StatusUpdateRequest request) {
        return airlineService.ban(id, request);
    }
}
