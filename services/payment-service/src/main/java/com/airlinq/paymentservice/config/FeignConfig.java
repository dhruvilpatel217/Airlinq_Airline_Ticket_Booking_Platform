package com.airlinq.paymentservice.config;

import com.airlinq.paymentservice.exception.DownstreamConflictException;
import com.airlinq.paymentservice.exception.RemoteServiceException;
import com.airlinq.paymentservice.exception.ResourceNotFoundException;
import feign.Response;
import feign.codec.ErrorDecoder;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Keeps booking-service's error code and details. A 409 with refundRequired = true is a
 * definitive business answer ("this money must go back"), while 5xx/timeouts mean "retry later".
 */
public class FeignConfig {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> {
            Map<String, String> details = new LinkedHashMap<>();
            String code = parse(response, details);
            return switch (response.status()) {
                case 404 -> new ResourceNotFoundException(code != null ? code : "BOOKING_NOT_FOUND");
                case 409 -> new DownstreamConflictException(code != null ? code : "CONFLICT", details);
                case 400 -> new IllegalArgumentException(code != null ? code : "DOWNSTREAM_BAD_REQUEST");
                default -> new RemoteServiceException("BOOKING_SERVICE_UNAVAILABLE", "booking-service");
            };
        };
    }

    private static String parse(Response response, Map<String, String> details) {
        if (response.body() == null) return null;
        try (InputStream body = response.body().asInputStream()) {
            JsonNode root = JSON.readTree(body.readAllBytes());
            JsonNode fields = root.path("fieldErrors");
            if (fields.isObject()) fields.properties().forEach(e -> details.put(e.getKey(), e.getValue().asString()));
            return root.path("code").isString() ? root.path("code").asString() : null;
        } catch (Exception unreadable) {
            return null;
        }
    }
}
