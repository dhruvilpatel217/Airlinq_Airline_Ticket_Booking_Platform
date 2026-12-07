package com.airlinq.seatservice.controller;

import com.airlinq.seatservice.dto.request.CreateSeatMapRequest;
import com.airlinq.seatservice.dto.response.SeatMapResponse;
import com.airlinq.seatservice.service.SeatMapService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/seat-maps")
public class SeatMapController {
    private final SeatMapService seatMapService;

    public SeatMapController(SeatMapService seatMapService) { this.seatMapService = seatMapService; }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public SeatMapResponse create(@Valid @RequestBody CreateSeatMapRequest request) { return seatMapService.create(request); }

    @GetMapping("/{id}")
    public SeatMapResponse getById(@PathVariable Long id) { return seatMapService.getById(id); }

    @GetMapping("/aircraft/{aircraftId}")
    public SeatMapResponse getByAircraft(@PathVariable Long aircraftId) { return seatMapService.getByAircraftId(aircraftId); }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) { seatMapService.delete(id); }
}
