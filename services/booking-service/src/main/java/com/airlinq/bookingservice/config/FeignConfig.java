package com.airlinq.bookingservice.config;

import com.airlinq.bookingservice.exception.DownstreamConflictException;
import com.airlinq.bookingservice.exception.RemoteServiceException;
import com.airlinq.bookingservice.exception.ResourceNotFoundException;
import feign.Response;
import feign.codec.ErrorDecoder;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

public class FeignConfig {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> {
            String service = serviceOf(methodKey);
            ParsedError error = parse(response);
            int status = response.status();
            if (status == 404) return new ResourceNotFoundException(error.getCode() != null ? error.getCode() : service.toUpperCase() + "_RESOURCE_NOT_FOUND");
            if (status == 409) return new DownstreamConflictException(error.getCode() != null ? error.getCode() : "CONFLICT", error.getDetails());
            if (status == 400) return new IllegalArgumentException(error.getCode() != null ? error.getCode() : "DOWNSTREAM_BAD_REQUEST");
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

    @Getter
    @AllArgsConstructor
    private static class ParsedError {
        private final String code;
        private final Map<String, String> details;
    }
}
