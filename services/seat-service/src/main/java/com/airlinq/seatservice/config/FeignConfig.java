package com.airlinq.seatservice.config;

import com.airlinq.seatservice.exception.RemoteServiceException;
import com.airlinq.seatservice.exception.ResourceNotFoundException;
import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.AccessDeniedException;

/** Downstream 404 stays 404; only real outages (5xx, no instance) become 503. */
public class FeignConfig {

    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> {
            boolean flight = methodKey.startsWith("FlightClient");
            int status = response.status();
            if (status == 404) {
                if (methodKey.contains("getFlightInstanceById")) return new ResourceNotFoundException("FLIGHT_INSTANCE_NOT_FOUND");
                if (methodKey.contains("getAircraftById")) return new ResourceNotFoundException("AIRCRAFT_NOT_FOUND");
                return new ResourceNotFoundException("AIRLINE_NOT_FOUND");
            }
            if (status == 401 || status == 403) return new AccessDeniedException("DEPENDENCY_ACCESS_DENIED");
            return flight
                    ? new RemoteServiceException("FLIGHT_SERVICE_UNAVAILABLE", "flight-ops-service")
                    : new RemoteServiceException("AIRLINE_SERVICE_UNAVAILABLE", "airline-service");
        };
    }
}
