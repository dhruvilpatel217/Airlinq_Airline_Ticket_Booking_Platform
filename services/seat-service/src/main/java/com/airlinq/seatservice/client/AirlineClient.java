package com.airlinq.seatservice.client;

import com.airlinq.seatservice.client.dto.AircraftResponse;
import com.airlinq.seatservice.client.dto.AirlineResponse;
import com.airlinq.seatservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "airline-service", configuration = FeignConfig.class)
public interface AirlineClient {
    @GetMapping("/api/airline/admin")
    AirlineResponse getOwnAirline();

    @GetMapping("/api/aircraft/{id}")
    AircraftResponse getAircraftById(@PathVariable("id") Long id);
}
