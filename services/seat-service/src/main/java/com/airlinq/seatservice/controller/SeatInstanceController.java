package com.airlinq.seatservice.controller;

import com.airlinq.seatservice.dto.request.GenerateSeatInstancesRequest;
import com.airlinq.seatservice.dto.response.AvailabilityResponse;
import com.airlinq.seatservice.dto.response.GenerationResponse;
import com.airlinq.seatservice.dto.response.SeatInstanceResponse;
import com.airlinq.seatservice.enums.CabinClass;
import com.airlinq.seatservice.service.SeatInstanceService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/seat-instances")
public class SeatInstanceController {
    private final SeatInstanceService seatInstanceService;

    public SeatInstanceController(SeatInstanceService seatInstanceService) { this.seatInstanceService = seatInstanceService; }

    @PostMapping("/generate")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public GenerationResponse generate(@Valid @RequestBody GenerateSeatInstancesRequest request) {
        return seatInstanceService.generate(request);
    }

    /** The seat-selection screen. */
    @GetMapping("/flight-instance/{flightInstanceId}")
    public List<SeatInstanceResponse> getForFlightInstance(@PathVariable Long flightInstanceId,
                                                           @RequestParam(required = false) CabinClass cabinClass) {
        return seatInstanceService.getForFlightInstance(flightInstanceId, cabinClass);
    }

    @GetMapping("/flight-instance/{flightInstanceId}/availability")
    public AvailabilityResponse getAvailability(@PathVariable Long flightInstanceId) {
        return seatInstanceService.getAvailability(flightInstanceId);
    }

    @GetMapping("/{id}")
    public SeatInstanceResponse getById(@PathVariable Long id) { return seatInstanceService.getById(id); }

    @PostMapping("/{id}/block")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public SeatInstanceResponse block(@PathVariable Long id) { return seatInstanceService.block(id); }

    @PostMapping("/{id}/unblock")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public SeatInstanceResponse unblock(@PathVariable Long id) { return seatInstanceService.unblock(id); }
}
