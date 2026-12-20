package com.whoisthegambleking.backend.exception;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.dto.response.ApiResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.http.HttpMethod;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import java.util.List;

@RestControllerAdvice
public class AppExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(AppExceptionHandler.class);

    @ExceptionHandler(RateLimitExceededException.class)
    ResponseEntity<ApiResponse<Void>> rateLimited(RateLimitExceededException e) {
        return ResponseEntity.status(e.getStatus())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(e.getRetryAfterSeconds()))
                .body(ApiResponse.failure(e.getErrorCode(), e.getMessage(), e.getDetails()));
    }

    @ExceptionHandler(AppException.class)
    ResponseEntity<ApiResponse<Void>> handle(AppException e) {
        return ResponseEntity.status(e.getStatus()).body(ApiResponse.failure(e.getErrorCode(), e.getMessage(), e.getDetails()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiResponse<Void>> validation(MethodArgumentNotValidException e) {
        var details = e.getBindingResult().getFieldErrors().stream()
                .map(f -> new ApiResponse.ValidationDetail(f.getField(), f.getDefaultMessage())).toList();
        return ResponseEntity.status(ErrorCode.VALIDATION_ERROR.getStatus())
                .body(ApiResponse.failure(ErrorCode.VALIDATION_ERROR, details));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, ConstraintViolationException.class,
            HandlerMethodValidationException.class, org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    ResponseEntity<ApiResponse<Void>> malformed(Exception e) {
        return error(ErrorCode.INVALID_REQUEST);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiResponse<Void>> tooLarge(Exception e) {
        return error(ErrorCode.FILE_TOO_LARGE);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiResponse<Void>> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
        return error(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiResponse<Void>> unsupportedMethod(HttpRequestMethodNotSupportedException e) {
        var code = ErrorCode.METHOD_NOT_ALLOWED;
        var response = ResponseEntity.status(code.getStatus());
        if (e.getSupportedHttpMethods() != null) response.allow(e.getSupportedHttpMethods().toArray(HttpMethod[]::new));
        return response.body(ApiResponse.failure(code, List.of()));
    }

    @ExceptionHandler({DataIntegrityViolationException.class, PessimisticLockingFailureException.class,
            org.springframework.orm.ObjectOptimisticLockingFailureException.class})
    ResponseEntity<ApiResponse<Void>> conflict(Exception e) {
        return error(ErrorCode.CONCURRENT_MODIFICATION);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiResponse<Void>> unexpected(Exception e) {
        log.error("Request failed: {}", e.getClass().getSimpleName());
        return error(ErrorCode.INTERNAL_ERROR);
    }

    private ResponseEntity<ApiResponse<Void>> error(ErrorCode code) {
        return ResponseEntity.status(code.getStatus()).body(ApiResponse.failure(code, List.of()));
    }
}
