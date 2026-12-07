package com.airlinq.airlineservice.config;

import com.airlinq.airlineservice.exception.ResourceNotFoundException;
import feign.Response;
import feign.codec.ErrorDecoder;

public class UserServiceErrorDecoder implements ErrorDecoder {

    @Override
    public Exception decode(String methodKey, Response response) {
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException("User service rejected the request");
            case 401, 403 -> new IllegalStateException("User service access denied");
            case 404 -> new ResourceNotFoundException("OWNER_NOT_FOUND");
            case 500, 502, 503, 504 -> new IllegalStateException("USER_SERVICE_UNAVAILABLE");
            default -> new IllegalStateException("REMOTE_ERROR");
        };
    }
}
