package com.airlinq.pricingservice.controller;

import com.airlinq.pricingservice.dto.request.CreateFareRequest;
import com.airlinq.pricingservice.dto.request.UpdateFareRequest;
import com.airlinq.pricingservice.dto.response.FareResponse;
import com.airlinq.pricingservice.dto.response.LowestFareResponse;
import com.airlinq.pricingservice.dto.response.PageResponse;
import com.airlinq.pricingservice.enums.CabinClass;
import com.airlinq.pricingservice.service.FareService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/fares")
public class FareController {
    private final FareService fareService;

    public FareController(FareService fareService) { this.fareService = fareService; }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public FareResponse create(@Valid @RequestBody CreateFareRequest request) { return fareService.create(request); }

    @GetMapping("/airline")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public PageResponse<FareResponse> getOwnFares(@RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        return fareService.getOwnFares(page, size);
    }

    @GetMapping("/lowest")
    public List<LowestFareResponse> getLowestFares(@RequestParam List<Long> flightInstanceIds,
                                                   @RequestParam(required = false) CabinClass cabinClass) {
        return fareService.getLowestFares(flightInstanceIds, cabinClass);
    }

    @GetMapping("/flight-instance/{flightInstanceId}")
    public List<FareResponse> getBookableFares(@PathVariable Long flightInstanceId,
                                               @RequestParam(required = false) CabinClass cabinClass) {
        return fareService.getBookableFares(flightInstanceId, cabinClass);
    }

    @GetMapping("/{id}")
    public FareResponse getById(@PathVariable Long id) { return fareService.getById(id); }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public FareResponse update(@PathVariable Long id, @Valid @RequestBody UpdateFareRequest request) {
        return fareService.update(id, request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivate(@PathVariable Long id) { fareService.deactivate(id); }
}
