package com.airlinq.airlineservice.controller;

import com.airlinq.airlineservice.dto.request.CreateAircraftRequest;
import com.airlinq.airlineservice.dto.request.UpdateAircraftRequest;
import com.airlinq.airlineservice.dto.response.AircraftResponse;
import com.airlinq.airlineservice.service.AircraftService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/aircraft")
public class AircraftController {

    private final AircraftService aircraftService;

    public AircraftController(AircraftService aircraftService) {
        this.aircraftService = aircraftService;
    }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public AircraftResponse create(@Valid @RequestBody CreateAircraftRequest request) {
        return aircraftService.create(request);
    }

    @GetMapping("/{id}")
    public AircraftResponse getById(@PathVariable Long id) {
        return aircraftService.getById(id);
    }

    @GetMapping("/all")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public List<AircraftResponse> getAllForOwner() {
        return aircraftService.getAllForOwner();
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public AircraftResponse update(@PathVariable Long id, @Valid @RequestBody UpdateAircraftRequest request) {
        return aircraftService.update(id, request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        aircraftService.delete(id);
    }
}
