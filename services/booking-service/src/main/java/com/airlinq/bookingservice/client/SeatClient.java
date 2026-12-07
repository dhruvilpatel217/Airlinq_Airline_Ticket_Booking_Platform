package com.airlinq.bookingservice.client;

import com.airlinq.bookingservice.client.dto.SeatCommands;
import com.airlinq.bookingservice.client.dto.SeatInstanceResponse;
import com.airlinq.bookingservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/** Public seat read + seat-service's internal inventory API (reached via Eureka, not the gateway). */
@FeignClient(name = "seat-service", configuration = FeignConfig.class)
public interface SeatClient {
    @GetMapping("/api/seat-instances/flight-instance/{flightInstanceId}")
    List<SeatInstanceResponse> getSeats(@PathVariable("flightInstanceId") Long flightInstanceId,
                                        @RequestParam("cabinClass") String cabinClass);

    @PostMapping("/internal/seat-instances/hold")
    SeatCommands.HoldResult hold(@RequestBody SeatCommands.Hold command);

    @PostMapping("/internal/seat-instances/confirm")
    SeatCommands.OperationResult confirm(@RequestBody SeatCommands.Confirm command);

    @PostMapping("/internal/seat-instances/release")
    SeatCommands.OperationResult release(@RequestBody SeatCommands.Release command);

    @PostMapping("/internal/seat-instances/cancel")
    SeatCommands.OperationResult cancel(@RequestBody SeatCommands.Release command);
}
