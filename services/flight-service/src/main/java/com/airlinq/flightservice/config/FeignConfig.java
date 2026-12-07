package com.airlinq.flightservice.config;

import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;

public class FeignConfig {
    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> new com.airlinq.flightservice.exception.RemoteServiceException(
                methodKey.startsWith("LocationClient") ? "LOCATION_SERVICE_UNAVAILABLE" : "AIRLINE_SERVICE_UNAVAILABLE",
                methodKey.startsWith("LocationClient") ? "location-service" : "airline-service");
    }
}
