package com.whoisthegambleking.backend.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.net.URI;
import java.time.Duration;

@ConfigurationProperties("app.audio-storage")
public record AudioStorageProperties(
        @DefaultValue("false") boolean enabled,
        String endpoint, String bucket, String accessKeyId, String secretAccessKey,
        @DefaultValue("20971520") long serverMaxBytes,
        @DefaultValue("5m") Duration uploadUrlTtl,
        @DefaultValue("1m") Duration previewUrlTtl,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @DefaultValue("30s") Duration apiTimeout,
        @DefaultValue("30s") Duration validationTimeout) {
    public AudioStorageProperties {
        if (serverMaxBytes < 20971520 || serverMaxBytes > Integer.MAX_VALUE - 8L) {
            throw new IllegalArgumentException("Audio ceiling must support 20 MiB and fit a bounded Java byte array");
        }
        bounded(uploadUrlTtl, Duration.ofMinutes(15), "Upload URL TTL");
        bounded(previewUrlTtl, Duration.ofMinutes(5), "Preview URL TTL");
        bounded(connectTimeout, Duration.ofSeconds(30), "Storage connect timeout");
        bounded(readTimeout, Duration.ofMinutes(1), "Storage read timeout");
        bounded(apiTimeout, Duration.ofMinutes(2), "Storage API timeout");
        bounded(validationTimeout, Duration.ofMinutes(2), "Audio validation timeout");
        if (connectTimeout.compareTo(apiTimeout) > 0 || readTimeout.compareTo(apiTimeout) > 0) {
            throw new IllegalArgumentException("Storage socket timeouts must not exceed API timeout");
        }
        if (enabled) {
            if (endpoint == null || !endpoint.matches("https://[a-z0-9-]+(?:\\.(?:eu|fedramp))?\\.r2\\.cloudflarestorage\\.com")) {
                throw new IllegalArgumentException("R2_ENDPOINT must be a private HTTPS R2 S3 endpoint without path/query/credentials");
            }
            if (bucket == null || !bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")) {
                throw new IllegalArgumentException("R2_BUCKET must be an explicit valid private bucket name");
            }
            if (accessKeyId == null || accessKeyId.isBlank() || secretAccessKey == null || secretAccessKey.isBlank()
                    || !accessKeyId.equals(accessKeyId.trim()) || !secretAccessKey.equals(secretAccessKey.trim())) {
                throw new IllegalArgumentException("Enabled R2 requires explicit R2_ACCESS_KEY_ID and R2_SECRET_ACCESS_KEY");
            }
        }
    }

    private static void bounded(Duration value, Duration maximum, String field) {
        if (value == null || value.isNegative() || value.isZero() || value.getNano() != 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(field + " must use positive bounded whole seconds");
        }
    }

    public URI endpointUri() { return URI.create(endpoint); }

    @Override public String toString() { return "AudioStorageProperties[enabled=" + enabled + ", credentials=[REDACTED]]"; }
}
