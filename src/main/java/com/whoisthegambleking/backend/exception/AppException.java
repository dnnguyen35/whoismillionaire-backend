package com.whoisthegambleking.backend.exception;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.dto.response.ApiResponse.ValidationDetail;
import org.springframework.http.HttpStatus;

import java.util.Objects;
import java.util.List;

public class AppException extends RuntimeException {
    private final ErrorCode errorCode;
    private final List<ValidationDetail> details;

    public AppException(ErrorCode errorCode) {
        this(errorCode, Objects.requireNonNull(errorCode, "errorCode").getMessage());
    }

    public AppException(ErrorCode errorCode, String message) {
        this(errorCode, message, List.of());
    }

    public AppException(ErrorCode errorCode, String message, List<ValidationDetail> details) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.details = List.copyOf(details);
    }

    public HttpStatus getStatus() { return errorCode.getStatus(); }
    public ErrorCode getErrorCode() { return errorCode; }
    public List<ValidationDetail> getDetails() { return details; }
}
