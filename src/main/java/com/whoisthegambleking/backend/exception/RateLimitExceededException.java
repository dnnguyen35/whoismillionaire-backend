package com.whoisthegambleking.backend.exception;

import com.whoisthegambleking.backend.enums.ErrorCode;

public class RateLimitExceededException extends AppException {
    private final long retryAfterSeconds;

    public RateLimitExceededException(long retryAfterSeconds) {
        super(ErrorCode.RATE_LIMITED);
        if (retryAfterSeconds < 1 || retryAfterSeconds > 86400) {
            throw new IllegalArgumentException("Retry-After must be between 1 and 86400 seconds");
        }
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() { return retryAfterSeconds; }
}
