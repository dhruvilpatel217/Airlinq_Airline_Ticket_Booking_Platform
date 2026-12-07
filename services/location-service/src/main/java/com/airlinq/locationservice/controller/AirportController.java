package com.airlinq.locationservice.controller;

import com.airlinq.locationservice.dto.request.AirportRequest;
import com.airlinq.locationservice.dto.response.AirportResponse;
import com.airlinq.locationservice.service.AirportService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/airport")
public class AirportController {

    private final AirportService airportService;

    public AirportController(AirportService airportService) {
        this.airportService = airportService;
    }

    @PostMapping
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public AirportResponse create(
            @Valid @RequestBody AirportRequest request)
    {
        return airportService.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public AirportResponse update(
            @PathVariable Long id,
            @Valid @RequestBody AirportRequest request
    ) {
        return airportService.update(id, request);
    }

    @GetMapping("/{id}")
    public AirportResponse getById(@PathVariable Long id) {
        return airportService.getById(id);
    }

    @GetMapping("/cityId/{cityId}")
    public List<AirportResponse> getByCityId(@PathVariable Long cityId) {
        return airportService.getByCityId(cityId);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        airportService.delete(id);
    }
}
