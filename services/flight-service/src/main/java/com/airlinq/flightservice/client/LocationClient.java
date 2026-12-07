package com.airlinq.flightservice.client;

import com.airlinq.flightservice.client.dto.AirportResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "location-service", configuration = com.airlinq.flightservice.config.FeignConfig.class)
public interface LocationClient {
    @GetMapping("/api/airport/{id}")
    AirportResponse getAirportById(@PathVariable("id") Long id);
}
