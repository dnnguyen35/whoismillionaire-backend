package com.whoisthegambleking.backend.configuration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@ConfigurationProperties("app.rate-limit")
@Validated
public record RateLimitProperties(
        @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9:_-]{0,63}") String namespace,
        @NotNull @Valid Redis redis,
        @NotNull @Valid Policy guest,
        @NotNull @Valid Policy login,
        @NotNull @Valid Policy refresh,
        @NotNull @Valid Policy register,
        @NotNull @Valid Policy passwordReset,
        @NotNull @Valid Policy questionReport
) {
    public record Policy(
            @Min(1) @Max(1_000_000) int limit,
            @NotNull @DurationMin(seconds = 1) @DurationMax(days = 1) Duration window
    ) {}

    public record Redis(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9.:%_-]{0,252}") String host,
            @Min(1) @Max(65535) int port,
            @Min(0) @Max(15) int database,
            String username,
            String password,
            boolean sslEnabled,
            @NotNull @DurationMin(millis = 1) @DurationMax(seconds = 10) Duration connectTimeout,
            @NotNull @DurationMin(millis = 1) @DurationMax(seconds = 10) Duration commandTimeout,
            @Min(1) @Max(10_000) int requestQueueSize,
            @Min(2) @Max(16) int ioThreads,
            @Min(2) @Max(16) int computationThreads
    ) {
        @Override
        public String toString() {
            return "Redis[host=" + host + ", port=" + port + ", database=" + database
                    + ", username=[REDACTED], password=[REDACTED], sslEnabled=" + sslEnabled
                    + ", connectTimeout=" + connectTimeout + ", commandTimeout=" + commandTimeout
                    + ", requestQueueSize=" + requestQueueSize + ", ioThreads=" + ioThreads
                    + ", computationThreads=" + computationThreads + "]";
        }
    }
}
