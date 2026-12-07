package com.airlinq.pricingservice.client;

import com.airlinq.pricingservice.client.dto.FlightInstanceResponse;
import com.airlinq.pricingservice.config.FeignConfig;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "flight-ops-service", configuration = FeignConfig.class)
public interface FlightClient {
    @GetMapping("/api/flight-instance/{id}")
    FlightInstanceResponse getFlightInstanceById(@PathVariable("id") Long id);
}
