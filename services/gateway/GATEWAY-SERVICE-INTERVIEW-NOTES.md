# Gateway Service: Purpose, Role, and How It Works in the Project

## 1. What is the Gateway?

The Gateway is the **entry point** of the microservices system.

It receives all client requests and routes them to the correct internal service.

In this project, the client does not directly call user-service. Instead, all requests first come to the gateway.

Example:

```text
Client -> http://localhost:8080
        -> Gateway
        -> user-service or other internal service
```

So the gateway acts as the **front door** of the application.

---

## 2. Why do we need a Gateway?

In a microservices project, there are many services. Clients should not know:

- which service is running on which port
- which service owns which endpoint
- how internal services are structured

The gateway hides that complexity.

### Without gateway

Client would need to know:

```text
http://localhost:5001/auth/signup
http://localhost:5001/api/users/profile
```

### With gateway

Client only calls:

```text
http://localhost:8080/auth/signup
http://localhost:8080/api/users/profile
```

This makes the system cleaner and more maintainable.

---

## 3. Main job of the Gateway

The gateway in this project does several important jobs:

1. Accepts public requests from the client
2. Routes requests to the correct backend service
3. Validates JWT token
4. Extracts identity claims from token
5. Sends important headers to downstream services
6. Protects internal services from direct public access

So the gateway is both:

- a routing layer
- a security layer

---

## 4. Gateway in this project

The gateway is a Spring Cloud Gateway application.

It is configured in:

- [services/gateway/src/main/resources/application.yml](src/main/resources/application.yml)

The important route configuration is:

```yml
spring:
  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: user-service
              uri: lb://user-service
              predicates:
                - Path=/auth/**,/api/users/**
```

### Meaning

Any request matching:

- `/auth/**`
- `/api/users/**`

will be routed to the service named:

```text
user-service
```

The prefix `lb://` means:

> load balance using service discovery (Eureka)

This is a core microservice concept.

---

## 5. What is `lb://user-service`?

`lb://user-service` means:

- find the service named `user-service` from Eureka
- choose one healthy instance
- route the request there

So the gateway is not calling a fixed host or port.

It asks Eureka:

> “Which instance of user-service is available?”

Then it forwards the request to that instance.

This makes the project scalable and dynamic.

---

## 6. Gateway flow in simple words

### Example request

```http
GET http://localhost:8080/api/users/profile
Authorization: Bearer <jwt>
```

### Flow

1. Client sends request to Gateway
2. Gateway receives request on port 8080
3. Gateway checks whether path is public or protected
4. If protected, gateway validates JWT
5. If JWT is valid, gateway extracts:
   - user id
   - email
   - role
6. Gateway adds headers to the forwarded request:
   - `X-User-Id`
   - `X-User-Email`
   - `X-User-Role`
7. Gateway sends the request to `user-service`
8. User-service reads those headers and authenticates the request

This is the complete gateway pattern in this project.

---

## 7. Gateway configuration file

File:
- [services/gateway/src/main/resources/application.yml](src/main/resources/application.yml)

Contents:

```yml
server:
  port: 8080

spring:
  application:
    name: gateway

  cloud:
    gateway:
      server:
        webflux:
          routes:
            - id: user-service
              uri: lb://user-service
              predicates:
                - Path=/auth/**,/api/users/**

eureka:
  client:
    service-url:
      defaultZone: ${EUREKA_URL:http://localhost:8761/eureka}
  instance:
    prefer-ip-address: true
    ip-address: 127.0.0.1
    non-secure-port: 8080

jwt:
  secret: ${JWT_SECRET_KEY}

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

### Explanation line by line

#### `server.port: 8080`
This means the gateway listens on port 8080.

#### `spring.application.name: gateway`
This gives the service the name `gateway`.

#### `spring.cloud.gateway.routes`
This is where you define request routing rules.

#### `uri: lb://user-service`
This tells the gateway to discover and send traffic to user-service using Eureka.

#### `predicates: Path=/auth/**,/api/users/**`
This means only these paths are routed to user-service.

#### `eureka.client.service-url.defaultZone`
This tells the gateway where Eureka Server is running.

#### `prefer-ip-address: true`
This ensures registration uses IP instead of hostname.

#### `jwt.secret`
This is required for the gateway to validate JWT tokens.

#### `management.endpoints.web.exposure.include`
This exposes health and info endpoints for monitoring.

---

## 8. Why gateway validates JWT

The gateway is the public entry point, so it validates the token before forwarding the request.

This is important because:

- user-service should not trust raw requests from the internet directly
- the gateway acts as a security boundary
- auth logic is centralized

Once the gateway verifies the token, it does not send the raw JWT to downstream services. Instead, it extracts identity data and sends only headers.

---

## 9. Gateway JWT filter

File:
- [services/gateway/src/main/java/com/airlinq/gateway/filter/JwtAuthenticationFilter.java](src/main/java/com/airlinq/gateway/filter/JwtAuthenticationFilter.java)

This class implements Spring Cloud Gateway `GlobalFilter`.

### Purpose

It intercepts every request and performs checks before route forwarding.

### What it does

1. Reads the request path
2. If path starts with `/auth/`, it allows it as public route
3. Otherwise it checks the `Authorization` header
4. Ensures the token is present and starts with `Bearer `
5. Validates token using `JwtService`
6. Extracts claims such as:
   - user id
   - email
   - role
7. Creates headers:
   - `X-User-Id`
   - `X-User-Email`
   - `X-User-Role`
8. Forwards the request to downstream service

### Important part

If token is missing or invalid, gateway responds with `401 Unauthorized`.

This is the exact place where unauthorized requests are rejected.

---

## 10. JwtService in the gateway

File:
- [services/gateway/src/main/java/com/airlinq/gateway/security/JwtService.java](src/main/java/com/airlinq/gateway/security/JwtService.java)

This class is responsible for validating JWTs.

### What it does

- reads `jwt.secret` from config
- builds a HMAC signing key
- parses JWT claims
- verifies token signature and validity

### Core methods

```java
public Claims extractAllClaims(String token)
public boolean isTokenValid(String token)
```

### Why it matters

If the secret is wrong or the token is expired, validation fails and the request is rejected with 401.

---

## 11. Why the gateway adds custom headers

After validating the JWT, the gateway does not simply forward the token again.

Instead it adds trusted headers:

```text
X-User-Id
X-User-Email
X-User-Role
```

These headers are then read by the user-service security filter.

This is a common design pattern in microservices:

- gateway authenticates the user
- gateway passes minimal trustable identity data downstream
- downstream services do not do raw JWT parsing every time

---

## 12. Security pattern used in this project

The architecture is:

```text
Client
  -> Gateway
      -> validate JWT
      -> add identity headers
  -> User Service
      -> read headers
      -> create Spring Security context
      -> authorize request
```

This keeps auth logic centralized and makes internal services simpler.

---

## 13. How user-service receives the request

File:
- [services/user-service/src/main/java/com/airlinq/userservice/config/HeaderAuthenticationFilter.java](../user-service/src/main/java/com/airlinq/userservice/config/HeaderAuthenticationFilter.java)

This filter reads the headers set by the gateway:

- `X-User-Id`
- `X-User-Email`
- `X-User-Role`

Then it creates a Spring `UsernamePasswordAuthenticationToken`.

So the service thinks the request is authenticated, even though the real JWT validation happened at the gateway layer.

This is a gateway-driven authentication model.

---

## 14. Controller behavior behind the gateway

File:
- [services/user-service/src/main/java/com/airlinq/userservice/controller/UserController.java](../user-service/src/main/java/com/airlinq/userservice/controller/UserController.java)

Example:

```java
@GetMapping("/profile")
@PreAuthorize("isAuthenticated()")
public ResponseEntity<UserResponse> getProfile(Authentication authentication) {
    Long userId = (Long) authentication.getPrincipal();
    return ResponseEntity.ok(userService.getProfile(userId));
}
```

This means the controller only allows requests that were authenticated by the security context.

The gateway created that security context indirectly by forwarding identity headers.

---

## 15. Role of Gateway with Eureka

Gateway by itself is not enough. It needs to know where services exist.

That is where Eureka enters the picture.

Gateway uses:

```yml
defaultZone: http://localhost:8761/eureka
```

So the gateway tells Spring Cloud:

> “I am a client of Eureka. Register me and fetch service metadata from the registry.”

Then it can discover `user-service` by name using the registry.

This is why a project with many services uses Gateway + Eureka together.

---

## 16. Why the gateway is essential in a large system

In a large application, the gateway is extremely important because it:

- centralizes public API access
- avoids exposing all internal services
- handles security in one place
- hides internal architecture from clients
- makes routing easier
- supports service discovery and load balancing

Without the gateway, each microservice would need to be exposed publicly and clients would need to know backend internals.

---

## 17. Example of gateway usage in real life

Imagine your app grows into:

- user-service
- order-service
- payment-service
- inventory-service
- notification-service

Then the client interacts only through:

```text
http://localhost:8080
```

The gateway decides which backend service handles which path:

```text
/api/users/** -> user-service
/api/orders/** -> order-service
/api/payments/** -> payment-service
```

This creates a clean API boundary.

---

## 18. Common interview questions on gateway

### Q1. What is a gateway in microservices?
**Answer:** It is the entry point for client requests and routes them to the correct internal service.

### Q2. Why do we use API Gateway?
**Answer:** To centralize routing, auth, and security, and to hide internal service details from the client.

### Q3. Why is JWT validation done in gateway?
**Answer:** Because the gateway is the public entry point and it can reject invalid requests before they reach internal services.

### Q4. Why does the gateway send headers like `X-User-Id`?
**Answer:** To pass trusted identity information to downstream services without exposing the raw JWT.

### Q5. Why use `lb://user-service`?
**Answer:** Because the gateway should discover the service through Eureka rather than using a hardcoded URL.

---

## 19. Short interview answer

> The gateway is the public entry point of the microservices system. It receives client requests, routes them to the correct internal service using service discovery, validates JWT tokens, and passes identity information to downstream services. In this project, the gateway protects the user-service by validating the request before forwarding it, and it uses Eureka to discover the user-service dynamically instead of hardcoded URLs.

---

## 20. Final summary

The gateway is one of the most important pieces in a microservice project because it acts as:

- router
- API entry point
- security layer
- service-discovery consumer
- identity forwarder

In this project, the gateway receives requests, validates JWT, discovers user-service through Eureka, and forwards user identity headers so internal services can authorize users safely.

---

## 21. Important points to remember

- gateway sits in front of all services
- it protects internal services
- it routes by path patterns
- it validates JWT at the edge
- it discovers services via Eureka
- it passes user identity to downstream services via headers
- it makes the project scalable and clean

---

## 22. One-line definition

Gateway is the front door of the microservices architecture, responsible for routing, security, and discovery-based communication between clients and internal services.
