package com.whoisthegambleking.backend.exception;

import com.whoisthegambleking.backend.dto.response.ApiResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppExceptionHandlerTest {
    private final AppExceptionHandler handler = new AppExceptionHandler();
    private final JsonMapper json = JsonMapper.builder().build();

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "VALIDATION_ERROR|400|Invalid request",
            "INVALID_REQUEST|400|Invalid request format or parameters",
            "UNSUPPORTED_MEDIA_TYPE|415|Unsupported media type",
            "FILE_TOO_LARGE|413|Maximum upload size is 10 MB",
            "INVALID_JSON|400|Expected an array matching the question-bank format; duplicate keys are forbidden",
            "QUESTION_ID_MISMATCH|400|Body ID must match the source ID in the URL",
            "QUESTION_NOT_FOUND|404|Question not found",
            "QUESTION_VERSION_NOT_FOUND|404|Question version not found",
            "PLAYER_NOT_FOUND|404|Player not found",
            "PLAYER_ALREADY_REGISTERED|409|Player already has an account",
            "REGISTRATION_CONFLICT|409|Registration could not be completed with these details",
            "INVALID_FILTER|400|Invalid filter parameters",
            "IMPORT_VALIDATION_FAILED|422|No data was written",
            "CONCURRENT_MODIFICATION|409|Data changed concurrently; retry the operation",
            "UNAUTHENTICATED|401|Authentication required",
            "FORBIDDEN|403|Access denied",
            "INVALID_TOKEN|401|Access token is invalid or expired",
            "RATE_LIMITED|429|Too many requests; try again later",
            "RATE_LIMIT_UNAVAILABLE|503|Request rate protection is temporarily unavailable",
            "INTERNAL_ERROR|500|Request could not be completed"
    })
    void centralMetadataProducesExpectedHttpAndJsonContract(ErrorCode code, int status, String message) {
        var exception = new AppException(code);
        assertThat(exception.getStatus().value()).isEqualTo(status);
        assertThat(exception.getMessage()).isEqualTo(message);

        var response = handler.handle(exception);
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().error().errorCode()).isSameAs(code);
        assertThat(response.getBody().error().message()).isEqualTo(message);
        assertThat(response.getBody().error().details()).isEmpty();
        // The enum has metadata, but its wire representation remains a string.
        assertThat(json.writeValueAsString(response.getBody()))
                .contains("\"errorCode\":\"" + code.name() + "\"");
    }

    @ParameterizedTest
    @CsvSource({"1", "600", "86400"})
    void quotaErrorHasBoundedRetryAfterAndStandardResponse(long seconds) {
        MDC.put("requestId", "rate-limit-trace");
        try {
            var response = handler.rateLimited(new RateLimitExceededException(seconds));
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo(Long.toString(seconds));
            assertThat(response.getBody().traceId()).isEqualTo("rate-limit-trace");
            assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.RATE_LIMITED);
            assertThat(response.getBody().error().details()).isEmpty();
        } finally {
            MDC.remove("requestId");
        }
    }

    @ParameterizedTest
    @CsvSource({"0", "-1", "86401", "9223372036854775807"})
    void retryAfterCannotBeNegativeZeroOrOverflowing(long seconds) {
        assertThatThrownBy(() -> new RateLimitExceededException(seconds)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void applicationValidationPreservesSafeImmutableFieldDetails() {
        var original = new java.util.ArrayList<ApiResponse.ValidationDetail>();
        original.add(new ApiResponse.ValidationDetail("nickname", "Nickname contains unsupported characters"));
        var exception = new AppException(ErrorCode.VALIDATION_ERROR, "Invalid request", original);
        original.clear();

        var response = handler.handle(exception);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().error().details()).containsExactly(
                new ApiResponse.ValidationDetail("nickname", "Nickname contains unsupported characters"));
        assertThatThrownBy(() -> exception.getDetails().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void specificFilterDetailPreservesEnumStatusAndCode() {
        var response = handler.handle(new AppException(ErrorCode.INVALID_FILTER, "Unsupported sort field"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.INVALID_FILTER);
        assertThat(response.getBody().error().message()).isEqualTo("Unsupported sort field");
    }

    @Test
    void validationPreservesFieldDetailsAndRequestTraceId() throws NoSuchMethodException {
        var errors = new BeanPropertyBindingResult(new Object(), "request");
        errors.addError(new FieldError("request", "status", "must not be null"));
        var parameter = new MethodParameter(getClass().getDeclaredMethod("sampleRequest", String.class), 0);
        var exception = new MethodArgumentNotValidException(parameter, errors);
        MDC.put("requestId", "test-request-id");
        try {
            var response = handler.validation(exception);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getBody().traceId()).isEqualTo("test-request-id");
            assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
            assertThat(response.getBody().error().details())
                    .containsExactly(new ApiResponse.ValidationDetail("status", "must not be null"));
        } finally {
            MDC.remove("requestId");
        }
    }

    @Test
    void malformedInputUsesCentralBadRequestError() {
        var response = handler.malformed(new IllegalArgumentException("internal parser details"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
        assertThat(response.getBody().error().message()).isEqualTo("Invalid request format or parameters");
    }

    @Test
    void uploadLimitUsesCentralPayloadTooLargeError() {
        var response = handler.tooLarge(new MaxUploadSizeExceededException(10 * 1024 * 1024));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.FILE_TOO_LARGE);
        assertThat(response.getBody().error().message()).isEqualTo("Maximum upload size is 10 MB");
    }

    @Test
    void unsupportedMediaTypeUses415WithoutExposingExceptionDetails() {
        var response = handler.unsupportedMediaType(new HttpMediaTypeNotSupportedException("private media parser details"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        assertThat(response.getBody().error().message()).isEqualTo("Unsupported media type");
        assertThat(json.writeValueAsString(response.getBody())).doesNotContain("private media parser details");
    }

    @Test
    void databaseConflictDoesNotExposeDatabaseDetails() {
        var response = handler.conflict(new DataIntegrityViolationException("private database details"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
        assertThat(json.writeValueAsString(response.getBody())).doesNotContain("private database details");
    }

    @Test
    void unexpectedFailureDoesNotExposeExceptionMessage() {
        var response = handler.unexpected(new IllegalStateException("private internal details"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().error().errorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR);
        assertThat(response.getBody().error().message()).isEqualTo("Request could not be completed");
        assertThat(json.writeValueAsString(response.getBody())).doesNotContain("private internal details");
    }

    @Test
    void responseFactoryUsesEnumDefaultMessage() {
        var body = ApiResponse.failure(ErrorCode.FORBIDDEN, List.of());
        assertThat(body.error().message()).isEqualTo("Access denied");
        assertThat(json.writeValueAsString(body)).contains("\"errorCode\":\"FORBIDDEN\"");
    }

    @Test
    void applicationExceptionRequiresAnErrorCode() {
        assertThatThrownBy(() -> new AppException(null)).isInstanceOf(NullPointerException.class);
    }

    private void sampleRequest(String status) {}
}
