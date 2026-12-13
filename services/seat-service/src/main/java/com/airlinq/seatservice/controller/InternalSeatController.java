package com.airlinq.seatservice.controller;

import com.airlinq.seatservice.dto.request.ConfirmSeatsRequest;
import com.airlinq.seatservice.dto.request.HoldSeatsRequest;
import com.airlinq.seatservice.dto.request.ReleaseSeatsRequest;
import com.airlinq.seatservice.dto.response.HoldResponse;
import com.airlinq.seatservice.dto.response.SeatOperationResponse;
import com.airlinq.seatservice.service.SeatHoldService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/seat-instances")
public class InternalSeatController {
    private final SeatHoldService holdService;

    public InternalSeatController(SeatHoldService holdService) { this.holdService = holdService; }

    @PostMapping("/hold")
    public HoldResponse hold(@Valid @RequestBody HoldSeatsRequest request) { return holdService.hold(request); }

    @PostMapping("/confirm")
    public SeatOperationResponse confirm(@Valid @RequestBody ConfirmSeatsRequest request) { return holdService.confirm(request); }

    @PostMapping("/release")
    public SeatOperationResponse release(@Valid @RequestBody ReleaseSeatsRequest request) { return holdService.release(request); }

    @PostMapping("/cancel")
    public SeatOperationResponse cancel(@Valid @RequestBody ReleaseSeatsRequest request) { return holdService.cancel(request); }
}
