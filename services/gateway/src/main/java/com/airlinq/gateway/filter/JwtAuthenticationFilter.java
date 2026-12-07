package com.airlinq.gateway.filter;

import com.airlinq.gateway.security.JwtService;
import io.jsonwebtoken.Claims;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import reactor.core.publisher.Mono;

@Component
public class JwtAuthenticationFilter implements GlobalFilter {

    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    //The gateway validates the JWT and acts as the security boundary. 
    // It extracts identity claims and forwards them as trusted headers to downstream services, 
    // which then create an authenticated session for business logic.
    @Override
    public Mono<Void> filter(
            ServerWebExchange exchange,
            GatewayFilterChain chain) {

        //Reads the url path
        String path = exchange.getRequest()
                .getURI()
                .getPath();

        /*
         * Public endpoints
         */
        // The Razorpay webhook carries no JWT; payment-service authenticates it by its HMAC signature.
        if (path.startsWith("/auth/") || path.equals("/api/payments/webhook")) {
            return chain.filter(
                    removeUserHeaders(exchange)
            );
        }

        /*
         * Remove any client-supplied X-User-* headers
         * before processing authentication.
         */
        // Remove any fake headers from the client
        ServerWebExchange cleanExchange =
                removeUserHeaders(exchange);

        String authorization =
                exchange.getRequest()
                        .getHeaders()
                        .getFirst(HttpHeaders.AUTHORIZATION);

        if (authorization == null ||
                !authorization.startsWith("Bearer ")) {

        //If no header or wrong format, request is rejected immediately.
            exchange.getResponse()
                    .setStatusCode(HttpStatus.UNAUTHORIZED);

            return exchange.getResponse().setComplete();
        }

        //This removes: and keeps only the actual token string.
        String token = authorization.substring(7);

        if (!jwtService.isTokenValid(token)) {

            exchange.getResponse()
                    .setStatusCode(HttpStatus.UNAUTHORIZED);

            return exchange.getResponse().setComplete();
        }

        Claims claims;

        try {
            claims = jwtService.extractAllClaims(token);
        } catch (Exception ex) {

            exchange.getResponse()
                    .setStatusCode(HttpStatus.UNAUTHORIZED);

            return exchange.getResponse().setComplete();
        }

        String userId = claims.getSubject();
        String email = claims.get("email", String.class);
        String role = claims.get("role", String.class);

        if (userId == null ||
                email == null ||
                role == null) {

            exchange.getResponse()
                    .setStatusCode(HttpStatus.UNAUTHORIZED);

            return exchange.getResponse().setComplete();
        }

        ServerHttpRequest request =
                cleanExchange.getRequest()
                        .mutate()
                        .header("X-User-Id", userId)
                        .header("X-User-Email", email)
                        .header("X-User-Role", role)
                        .build();

        return chain.filter(
                cleanExchange.mutate()
                        .request(request)
                        .build()
        );
    }

    private ServerWebExchange removeUserHeaders(ServerWebExchange exchange) 
    {
        ServerHttpRequest request =
                exchange.getRequest()
                        .mutate()
                        .headers(headers -> {
                            headers.remove("X-User-Id");
                            headers.remove("X-User-Email");
                            headers.remove("X-User-Role");
                        })
                        .build();

        return exchange.mutate()
                .request(request)
                .build();
    }
}