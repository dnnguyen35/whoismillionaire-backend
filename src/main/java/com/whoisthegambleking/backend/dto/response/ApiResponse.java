package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.ErrorCode;

import java.util.List;

public record ApiResponse<T>(T data, ApiError error, String traceId) {
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(data, null, org.slf4j.MDC.get("requestId"));
    }

    public static ApiResponse<Void> failure(ErrorCode code, List<ValidationDetail> details) {
        return failure(code, code.getMessage(), details);
    }

    public static ApiResponse<Void> failure(ErrorCode code, String message, List<ValidationDetail> details) {
        return new ApiResponse<>(null, new ApiError(code, message, details), org.slf4j.MDC.get("requestId"));
    }

    public record ApiError(ErrorCode errorCode, String message, List<ValidationDetail> details) {}
    public record ValidationDetail(String field, String message) {}
}
