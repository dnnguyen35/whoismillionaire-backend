package com.whoisthegambleking.backend.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.net.URI;
import java.time.Duration;

@ConfigurationProperties("app.password-recovery")
public record PasswordRecoveryProperties(Duration lifetime, boolean deliveryEnabled, String encryptionKey,
                                          String resetUrl, String from) {
    public PasswordRecoveryProperties {
        if (lifetime == null) lifetime = Duration.ofMinutes(15);
        if (lifetime.compareTo(Duration.ofMinutes(5)) < 0 || lifetime.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Reset lifetime must be 5 to 60 minutes");
        }
        if (resetUrl == null) resetUrl = "http://localhost:5173/reset-password";
        var uri = URI.create(resetUrl);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Reset URL must be an absolute HTTP(S) URL without credentials/query/fragment");
        }
        if (from == null) from = "noreply@example.invalid";
        if (from.isBlank() || from.indexOf('\r') >= 0 || from.indexOf('\n') >= 0) throw new IllegalArgumentException("Invalid mail sender");
    }
    @Override public String toString() { return "PasswordRecoveryProperties[encryptionKey=[REDACTED]]"; }
}
