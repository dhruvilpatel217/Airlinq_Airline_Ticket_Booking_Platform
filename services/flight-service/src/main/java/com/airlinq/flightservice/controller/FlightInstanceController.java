package com.airlinq.flightservice.controller;

import com.airlinq.flightservice.dto.request.GenerateInstancesRequest;
import com.airlinq.flightservice.dto.request.InstanceStatusRequest;
import com.airlinq.flightservice.dto.request.SearchFlightInstanceRequest;
import com.airlinq.flightservice.dto.response.FlightInstanceResponse;
import com.airlinq.flightservice.dto.response.GenerationResponse;
import com.airlinq.flightservice.dto.response.PageResponse;
import com.airlinq.flightservice.service.FlightInstanceService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/flight-instance")
public class FlightInstanceController {
    private final FlightInstanceService instanceService;
    public FlightInstanceController(FlightInstanceService instanceService) { this.instanceService = instanceService; }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public GenerationResponse generate(@Valid @RequestBody GenerateInstancesRequest request) { return instanceService.generate(request); }

    @PostMapping("/search")
    public PageResponse<FlightInstanceResponse> search(@RequestBody SearchFlightInstanceRequest request) { return instanceService.search(request); }

    @GetMapping("/bulk")
    public List<FlightInstanceResponse> getBulk(@RequestParam List<Long> ids) { return instanceService.getBulk(ids); }

    @GetMapping("/{id}")
    public FlightInstanceResponse getById(@PathVariable Long id) { return instanceService.getById(id); }

    @PostMapping("/status/{id}")
    @PreAuthorize("hasAnyRole('AIRLINE_OWNER', 'SYSTEM_ADMIN')")
    public FlightInstanceResponse changeStatus(@PathVariable Long id, @Valid @RequestBody InstanceStatusRequest request) { return instanceService.changeStatus(id, request); }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public FlightInstanceResponse update(@PathVariable Long id, @Valid @RequestBody InstanceStatusRequest request) { return instanceService.update(id, request); }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) { instanceService.delete(id); }
}
