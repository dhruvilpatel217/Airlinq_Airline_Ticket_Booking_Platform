package com.airlinq.airlineservice.config;

import com.airlinq.airlineservice.client.UserClient;
import com.airlinq.airlineservice.client.dto.UserResponse;
import com.airlinq.airlineservice.exception.RemoteServiceException;
import com.airlinq.airlineservice.exception.ResourceNotFoundException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.concurrent.CompletableFuture;

@Service
public class UserLookupService {

    private final UserClient userClient;

    public UserLookupService(UserClient userClient) {
        this.userClient = userClient;
    }

    /**
     * The TimeLimiter needs a CompletableFuture, so the Feign call runs on another thread.
     * FeignRequestInterceptor reads the caller's X-User-* headers from RequestContextHolder,
     * which is thread-bound: capture the request attributes here and re-bind them on the worker
     * thread, otherwise user-service receives an anonymous call and answers 403.
     */
    @CircuitBreaker(name = "userService", fallbackMethod = "fallbackUserLookup")
    @TimeLimiter(name = "userService")
    public CompletableFuture<UserResponse> getUserById(Long userId) {
        RequestAttributes callerRequest = RequestContextHolder.getRequestAttributes();
        return CompletableFuture.supplyAsync(() -> {
            RequestContextHolder.setRequestAttributes(callerRequest);
            try {
                return userClient.getUserById(userId);
            } finally {
                RequestContextHolder.resetRequestAttributes();
            }
        });
    }

    public CompletableFuture<UserResponse> fallbackUserLookup(Long userId, Throwable throwable) {
        if (throwable instanceof ResourceNotFoundException) {
            throw new ResourceNotFoundException("OWNER_NOT_FOUND");
        }
        throw new RemoteServiceException("USER_SERVICE_UNAVAILABLE");
    }
}
