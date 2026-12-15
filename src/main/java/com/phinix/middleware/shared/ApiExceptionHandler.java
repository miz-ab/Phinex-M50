package com.phinix.middleware.shared;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    @ExceptionHandler(ApiFailure.class)
    public ProblemDetail failure(ApiFailure ex) { return ProblemDetail.forStatusAndDetail(ex.status(), ex.getMessage()); }
    @ExceptionHandler({IllegalArgumentException.class, ConstraintViolationException.class})
    public ProblemDetail invalid(RuntimeException ex) { return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage()); }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail validation(MethodArgumentNotValidException ex) {
        var errors = ex.getBindingResult().getFieldErrors().stream().map(e -> e.getField() + ": " + e.getDefaultMessage()).toList();
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, String.join("; ", errors));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail unreadable() { return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid JSON body or unsupported field"); }
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class})
    public ProblemDetail invalidParameter() { return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request parameter or identifier"); }
    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail missingRoute() { return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Endpoint not found"); }
    @ExceptionHandler(Exception.class)
    public ProblemDetail unexpected(Exception ex) {
        // Database exception messages may include SQL values; never log request bodies/PHI.
        log.error("API operation failed ({})", ex.getClass().getSimpleName());
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Operation failed; inspect service health and retry using the same orderId");
    }
}
