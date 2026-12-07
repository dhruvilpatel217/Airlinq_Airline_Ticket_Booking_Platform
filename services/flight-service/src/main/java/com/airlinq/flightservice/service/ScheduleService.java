package com.airlinq.flightservice.service;

import com.airlinq.flightservice.dto.request.CreateScheduleRequest;
import com.airlinq.flightservice.dto.request.UpdateScheduleRequest;
import com.airlinq.flightservice.dto.response.ScheduleResponse;

import java.util.List;

public interface ScheduleService {
    ScheduleResponse create(CreateScheduleRequest request);
    ScheduleResponse getById(Long id);
    List<ScheduleResponse> getOwnSchedules();
    ScheduleResponse update(Long id, UpdateScheduleRequest request);
    void delete(Long id);
}
