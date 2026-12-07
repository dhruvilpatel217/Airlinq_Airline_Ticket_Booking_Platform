package com.airlinq.flightservice.client;

import com.airlinq.flightservice.client.dto.AircraftResponse;
import com.airlinq.flightservice.client.dto.AirlineResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "airline-service", configuration = com.airlinq.flightservice.config.FeignConfig.class)
public interface AirlineClient {
    @GetMapping("/api/airline/{id}")
    AirlineResponse getAirlineById(@PathVariable("id") Long id);

    @GetMapping("/api/airline/admin")
    AirlineResponse getOwnAirline();

    @GetMapping("/api/aircraft/{id}")
    AircraftResponse getAircraftById(@PathVariable("id") Long id);
}
