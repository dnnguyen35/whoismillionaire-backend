package com.whoisthegambleking.backend.configuration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties("app.auth")
public record AuthProperties(
        @DefaultValue("15m") @NotNull @DurationMin(minutes = 1) @DurationMax(hours = 1)
        Duration accessLifetime,
        @DefaultValue("7d") @NotNull @DurationMin(hours = 1) @DurationMax(days = 30)
        Duration familyLifetime
) {
    @AssertTrue(message = "Token lifetimes must use whole seconds")
    public boolean isWholeSeconds() {
        return (accessLifetime == null || accessLifetime.getNano() == 0)
                && (familyLifetime == null || familyLifetime.getNano() == 0);
    }
}
