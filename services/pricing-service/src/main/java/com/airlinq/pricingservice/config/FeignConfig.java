package com.airlinq.pricingservice.config;

import com.airlinq.pricingservice.exception.RemoteServiceException;
import com.airlinq.pricingservice.exception.ResourceNotFoundException;
import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.AccessDeniedException;

/**
 * Translates downstream HTTP errors into this service's exceptions.
 *
 * Only real outages (5xx, load balancer has no instance) become 503. A 404 from a
 * dependency is a business fact ("that flight instance does not exist"), so it stays a 404.
 */
public class FeignConfig {

    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> {
            String service = methodKey.startsWith("FlightClient") ? "flight-ops-service" : "airline-service";
            int status = response.status();
            if (status == 404) {
                return new ResourceNotFoundException(notFoundCode(methodKey));
            }
            if (status == 401 || status == 403) {
                return new AccessDeniedException("DEPENDENCY_ACCESS_DENIED");
            }
            String code = service.equals("flight-ops-service") ? "FLIGHT_SERVICE_UNAVAILABLE" : "AIRLINE_SERVICE_UNAVAILABLE";
            return new RemoteServiceException(code, service);
        };
    }

    private static String notFoundCode(String methodKey) {
        if (methodKey.contains("getFlightInstanceById")) return "FLIGHT_INSTANCE_NOT_FOUND";
        if (methodKey.contains("getAircraftById")) return "AIRCRAFT_NOT_FOUND";
        return "AIRLINE_NOT_FOUND";
    }
}
