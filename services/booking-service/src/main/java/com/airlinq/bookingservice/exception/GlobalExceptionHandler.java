package com.airlinq.bookingservice.exception;

import com.airlinq.bookingservice.dto.response.ApiError;
import feign.RetryableException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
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

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ApiError> missingHeader(MissingRequestHeaderException ex, HttpServletRequest request) {
        String code = "Idempotency-Key".equalsIgnoreCase(ex.getHeaderName()) ? "IDEMPOTENCY_KEY_REQUIRED" : "MISSING_HEADER";
        return build(HttpStatus.BAD_REQUEST, code, "Required header missing: " + ex.getHeaderName(), request, null);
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

    @ExceptionHandler(ResourceNotFoundException.class)
    ResponseEntity<ApiError> notFound(ResourceNotFoundException ex, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, ex.getMessage(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(IdempotencyKeyMismatchException.class)
    ResponseEntity<ApiError> idempotencyMismatch(IdempotencyKeyMismatchException ex, HttpServletRequest request) {
        return build(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage(),
                "This Idempotency-Key was already used for a different request. Use a new key.", request, null);
    }

    /** A dependency's 409 (e.g. SEATS_UNAVAILABLE) is passed through with its code and details. */
    @ExceptionHandler(DownstreamConflictException.class)
    ResponseEntity<ApiError> downstreamConflict(DownstreamConflictException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.code(), ex.code(), request, ex.getDetails().isEmpty() ? null : ex.getDetails());
    }

    @ExceptionHandler(RefundRequiredException.class)
    ResponseEntity<ApiError> refundRequired(RefundRequiredException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), "Payment can not be applied to this booking; refund required", request,
                Map.of("refundRequired", "true"));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ApiError> concurrentModification(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, "BOOKING_CHANGED_CONCURRENTLY", "The booking changed concurrently. Reload it.", request, null);
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ApiError> conflict(IllegalStateException ex, HttpServletRequest request) {
        return build(HttpStatus.CONFLICT, ex.getMessage(), ex.getMessage(), request, null);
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
