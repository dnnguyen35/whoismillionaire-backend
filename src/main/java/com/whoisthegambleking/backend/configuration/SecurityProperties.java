package com.whoisthegambleking.backend.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

@Validated
@ConfigurationProperties("app.security")
public record SecurityProperties(@NotBlank String issuer, @NotBlank String audience,
                                 String secretKey, @NotEmpty List<String> allowedOrigins) {
    @Override
    public String toString() {
        return "SecurityProperties[issuer=" + issuer + ", audience=" + audience
                + ", secretKey=[REDACTED], allowedOrigins=" + allowedOrigins + "]";
    }
}
