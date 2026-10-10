package com.enterprise.openfinance.consentauthorization.infrastructure.rest;

import com.enterprise.openfinance.consentauthorization.domain.exception.AccountDirectoryUnavailableException;
import com.enterprise.openfinance.consentauthorization.domain.exception.AccountSelectionNotPermittedException;
import com.enterprise.openfinance.consentauthorization.domain.exception.OAuthProtocolException;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.ErrorResponse;
import com.enterprise.openfinance.consentauthorization.infrastructure.rest.dto.OAuthErrorResponse;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.exception.InternalAuthenticationException;
import com.enterprise.openfinance.consentauthorization.domain.jwtlifecycle.exception.InternalTokenUnauthorizedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class ConsentExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleBadRequest(IllegalArgumentException exception,
                                                          HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of("INVALID_REQUEST", exception.getMessage(), interactionId(request)));
    }

    /**
     * Malformed requests (bean validation, unreadable body, missing header, wrong
     * parameter type) are 400 with the standard error body. Messages name the field,
     * header or parameter only and never echo the submitted value.
     */
    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HandlerMethodValidationException.class,
            ConstraintViolationException.class,
            HttpMessageNotReadableException.class,
            MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ErrorResponse> handleInvalidRequest(Exception exception, HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of("INVALID_REQUEST", invalidRequestMessage(exception), interactionId(request)));
    }

    private static String invalidRequestMessage(Exception exception) {
        if (exception instanceof MethodArgumentNotValidException invalid) {
            return invalid.getBindingResult().getFieldErrors().stream()
                    .map(error -> error.getField() + ": " + error.getDefaultMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
        }
        if (exception instanceof HandlerMethodValidationException invalid) {
            return invalid.getAllValidationResults().stream()
                    .map(result -> result.getMethodParameter().getParameterName() + ": "
                            + result.getResolvableErrors().stream()
                                    .map(error -> error.getDefaultMessage())
                                    .collect(Collectors.joining(", ")))
                    .sorted()
                    .collect(Collectors.joining("; "));
        }
        if (exception instanceof ConstraintViolationException invalid) {
            return invalid.getConstraintViolations().stream()
                    .map(violation -> lastNode(violation.getPropertyPath().toString()) + ": " + violation.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
        }
        if (exception instanceof MissingRequestHeaderException missing) {
            return "required header " + missing.getHeaderName() + " is missing";
        }
        if (exception instanceof MethodArgumentTypeMismatchException mismatch) {
            return "parameter " + mismatch.getName() + " has an invalid value";
        }
        return "request body is missing or malformed";
    }

    private static String lastNode(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? path : path.substring(dot + 1);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> handleConflict(IllegalStateException exception,
                                                        HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ErrorResponse.of("CONFLICT", exception.getMessage(), interactionId(request)));
    }

    @ExceptionHandler(ConsentAccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleForbidden(ConsentAccessDeniedException exception,
                                                         HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ErrorResponse.of("FORBIDDEN", exception.getMessage(), interactionId(request)));
    }

    /** One constant body for an unknown id and for a consent the caller may not see. */
    @ExceptionHandler(ConsentNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound(ConsentNotFoundException exception,
                                                        HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ErrorResponse.of("NOT_FOUND", "consent not found", interactionId(request)));
    }

    @ExceptionHandler(AccountSelectionNotPermittedException.class)
    public ResponseEntity<ErrorResponse> handleAccountNotPermitted(AccountSelectionNotPermittedException exception,
                                                                   HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ErrorResponse.of("ACCOUNT_NOT_PERMITTED", exception.getMessage(), interactionId(request)));
    }

    /** Ownership could not be checked: fail closed and let the channel retry. */
    @ExceptionHandler(AccountDirectoryUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleAccountDirectoryUnavailable(AccountDirectoryUnavailableException exception,
                                                                          HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ErrorResponse.of("ACCOUNT_DIRECTORY_UNAVAILABLE",
                        "account ownership could not be verified; retry later", interactionId(request)));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleUnauthenticated(AuthenticationException exception,
                                                               HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse.of("UNAUTHORIZED", exception.getMessage(), interactionId(request)));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleConcurrentUpdate(OptimisticLockingFailureException exception,
                                                                HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ErrorResponse.of("CONCURRENT_UPDATE", "consent was changed concurrently; retry", interactionId(request)));
    }

    @ExceptionHandler(OAuthProtocolException.class)
    public ResponseEntity<OAuthErrorResponse> handleOAuthException(OAuthProtocolException exception) {
        HttpStatus status = "access_denied".equals(exception.getError()) ? HttpStatus.FORBIDDEN : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status)
                .body(OAuthErrorResponse.of(exception.getError(), exception.getMessage()));
    }

    @ExceptionHandler(InternalAuthenticationException.class)
    public ResponseEntity<ErrorResponse> handleInternalAuthentication(InternalAuthenticationException exception,
                                                                      HttpServletRequest request) {
        HttpStatus status = exception.isThrottled() ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.UNAUTHORIZED;
        String code = exception.isThrottled() ? "AUTH_RATE_LIMITED" : "INVALID_CREDENTIALS";
        return ResponseEntity.status(status)
                .body(ErrorResponse.of(code, exception.getMessage(), interactionId(request)));
    }

    @ExceptionHandler(InternalTokenUnauthorizedException.class)
    public ResponseEntity<ErrorResponse> handleTokenUnauthorized(InternalTokenUnauthorizedException exception,
                                                                 HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse.of("UNAUTHORIZED", exception.getMessage(), interactionId(request)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception exception,
                                                          HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("INTERNAL_ERROR", "Unexpected error occurred", interactionId(request)));
    }

    private static String interactionId(HttpServletRequest request) {
        return request.getHeader("X-FAPI-Interaction-ID");
    }
}
