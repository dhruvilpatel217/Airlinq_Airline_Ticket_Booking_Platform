package com.airlinq.bookingservice.config;

import com.airlinq.bookingservice.exception.DownstreamConflictException;
import com.airlinq.bookingservice.exception.RemoteServiceException;
import com.airlinq.bookingservice.exception.ResourceNotFoundException;
import feign.Response;
import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns downstream error responses into exceptions that carry the downstream error CODE.
 *
 * The code matters for the saga: a 409 SEATS_UNAVAILABLE from seat-service is a definitive
 * "no" (nothing was held, no compensation needed), while a 5xx or timeout means "outcome
 * unknown" (the hold may have landed, so booking-service must compensate with a release).
 */
public class FeignConfig {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> {
            String service = serviceOf(methodKey);
            ParsedError error = parse(response);
            int status = response.status();
            if (status == 404) return new ResourceNotFoundException(error.code != null ? error.code : service.toUpperCase() + "_RESOURCE_NOT_FOUND");
            if (status == 409) return new DownstreamConflictException(error.code != null ? error.code : "CONFLICT", error.details);
            if (status == 400) return new IllegalArgumentException(error.code != null ? error.code : "DOWNSTREAM_BAD_REQUEST");
            if (status == 401 || status == 403) return new AccessDeniedException("DEPENDENCY_ACCESS_DENIED");
            return new RemoteServiceException(service.toUpperCase().replace('-', '_') + "_UNAVAILABLE", service);
        };
    }

    private static String serviceOf(String methodKey) {
        if (methodKey.startsWith("SeatClient")) return "seat-service";
        if (methodKey.startsWith("PricingClient")) return "pricing-service";
        if (methodKey.startsWith("PaymentClient")) return "payment-service";
        return "flight-service";
    }

    private static ParsedError parse(Response response) {
        if (response.body() == null) return new ParsedError(null, Map.of());
        try (InputStream body = response.body().asInputStream()) {
            JsonNode root = JSON.readTree(body.readAllBytes());
            String code = root.path("code").isString() ? root.path("code").asString() : null;
            Map<String, String> details = new LinkedHashMap<>();
            JsonNode fields = root.path("fieldErrors");
            if (fields.isObject()) {
                fields.properties().forEach(entry -> details.put(entry.getKey(), entry.getValue().asString()));
            }
            return new ParsedError(code, details);
        } catch (Exception unreadable) {
            return new ParsedError(null, Map.of());
        }
    }

    private record ParsedError(String code, Map<String, String> details) {
    }
}
