package com.airlinq.flightservice.controller;

import com.airlinq.flightservice.dto.request.CreateScheduleRequest;
import com.airlinq.flightservice.dto.request.UpdateScheduleRequest;
import com.airlinq.flightservice.dto.response.ScheduleResponse;
import com.airlinq.flightservice.service.ScheduleService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/schedule")
public class ScheduleController {
    private final ScheduleService scheduleService;
    public ScheduleController(ScheduleService scheduleService) { this.scheduleService = scheduleService; }

    @PostMapping
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.CREATED)
    public ScheduleResponse create(@Valid @RequestBody CreateScheduleRequest request) { return scheduleService.create(request); }

    @GetMapping("/airline")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public List<ScheduleResponse> getOwnSchedules() { return scheduleService.getOwnSchedules(); }

    @GetMapping("/{id}")
    public ScheduleResponse getById(@PathVariable Long id) { return scheduleService.getById(id); }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    public ScheduleResponse update(@PathVariable Long id, @Valid @RequestBody UpdateScheduleRequest request) { return scheduleService.update(id, request); }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('AIRLINE_OWNER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) { scheduleService.delete(id); }
}
