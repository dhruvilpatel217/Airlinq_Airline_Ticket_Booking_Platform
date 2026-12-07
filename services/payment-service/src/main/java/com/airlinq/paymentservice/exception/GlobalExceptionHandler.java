package com.airlinq.paymentservice.exception;

import com.airlinq.paymentservice.dto.response.ApiError;
import com.airlinq.paymentservice.gateway.PaymentGatewayException;
import feign.RetryableException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        Map<String, String> fields = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(error -> fields.put(error.getField(), error.getDefaultMessage()));
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed", request, fields);
    }

    @ExceptionHandler({IllegalArgumentException.class, ConstraintViolationException.class})
    ResponseEntity<ApiError> badRequest(Exception ex, HttpServletRequest request) {
        String code = ex.getMessage() == null ? "VALIDATION_FAILED" : ex.getMessage();
        return build(HttpStatus.BAD_REQUEST, code, ex.getMessage(), request, null);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ApiError> malformed(Exception ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Request body or parameters could not be read", request, null);
    }

    @ExceptionHandler(InvalidSignatureException.class)
    ResponseEntity<ApiError> invalidSignature(InvalidSignatureException ex, HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, ex.getMessage(), "Signature verification failed", request, null);
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    ResponseEntity<ApiError> notFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, ex.getMessage(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(DownstreamConflictException.class)
    ResponseEntity<ApiError> downstreamConflict(DownstreamConflictException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.code(), ex.code(), request, ex.getDetails().isEmpty() ? null : ex.getDetails());
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ApiError> conflict(IllegalStateException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(PaymentGatewayException.class)
    ResponseEntity<ApiError> gateway(PaymentGatewayException ex, HttpServletRequest request) {
        HttpStatus status = ex.isRetryable() || "PAYMENT_GATEWAY_NOT_CONFIGURED".equals(ex.getMessage())
                ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
        return build(status, ex.getMessage(), "Payment gateway error", request, null);
    }

    @ExceptionHandler(RemoteServiceException.class)
    ResponseEntity<ApiError> remote(RemoteServiceException ex, HttpServletRequest request) {
        return build(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(RetryableException.class)
    ResponseEntity<ApiError> unreachable(RetryableException ex, HttpServletRequest request) {
        return build(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE", "A downstream service did not respond", request, null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> denied(AccessDeniedException ex, HttpServletRequest request) {
        return build(HttpStatus.FORBIDDEN, "ACCESS_DENIED", ex.getMessage(), request, null);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> integrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "CONSTRAINT_VIOLATION", "A database constraint was violated", request, null);
    }

    private ResponseEntity<ApiError> build(HttpStatus status, String code, String message, HttpServletRequest request, Map<String, String> fields) {
        return ResponseEntity.status(status).body(ApiError.builder().timestamp(LocalDateTime.now()).status(status.value())
                .error(status.getReasonPhrase()).code(code).message(message).path(request.getRequestURI()).fieldErrors(fields).build());
    }
}
