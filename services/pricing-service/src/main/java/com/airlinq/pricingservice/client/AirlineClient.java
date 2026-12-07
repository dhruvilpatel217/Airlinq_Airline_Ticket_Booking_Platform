package com.airlinq.pricingservice.client;

import com.airlinq.pricingservice.client.dto.AircraftResponse;
import com.airlinq.pricingservice.client.dto.AirlineResponse;
import com.airlinq.pricingservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "airline-service", configuration = FeignConfig.class)
public interface AirlineClient {
    /** Airline owned by the caller (identity travels in the forwarded X-User-* headers). */
    @GetMapping("/api/airline/admin")
    AirlineResponse getOwnAirline();

    @GetMapping("/api/aircraft/{id}")
    AircraftResponse getAircraftById(@PathVariable("id") Long id);
}
