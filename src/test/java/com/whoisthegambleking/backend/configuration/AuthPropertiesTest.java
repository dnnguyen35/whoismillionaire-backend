package com.whoisthegambleking.backend.configuration;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class AuthPropertiesTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            }).withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void bindsDefaultsWithoutAnyExternalServices() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(AuthProperties.class);
            assertThat(properties.accessLifetime()).isEqualTo(Duration.ofMinutes(15));
            assertThat(properties.familyLifetime()).isEqualTo(Duration.ofDays(7));
        });
    }

    @ParameterizedTest
    @CsvSource({"1m,1h,60,3600", "1h,30d,3600,2592000", "61s,3601s,61,3601"})
    void bindsOverridesAndInclusiveBoundaries(String access, String family, long accessSeconds, long familySeconds) {
        runner.withPropertyValues("app.auth.access-lifetime=" + access, "app.auth.family-lifetime=" + family)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(AuthProperties.class);
                    assertThat(properties.accessLifetime()).isEqualTo(Duration.ofSeconds(accessSeconds));
                    assertThat(properties.familyLifetime()).isEqualTo(Duration.ofSeconds(familySeconds));
                });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "access-lifetime|0s", "access-lifetime|-1s", "access-lifetime|59s", "access-lifetime|3601s",
            "access-lifetime|60.5s", "access-lifetime|PT60.5S", "access-lifetime|invalid",
            "family-lifetime|3599s", "family-lifetime|0s", "family-lifetime|31d",
            "family-lifetime|PT3600.5S", "family-lifetime|invalid"
    })
    void rejectsOutOfBoundsFractionalAndMalformedLifetimes(String field, String value) {
        runner.withPropertyValues("app.auth." + field + "=" + value)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void rejectsMissingDurationsWhenValidatedDirectly() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(new AuthProperties(null, null)))
                    .extracting(violation -> violation.getPropertyPath().toString())
                    .containsExactlyInAnyOrder("accessLifetime", "familyLifetime");
        }
    }

    @Test
    void applicationYamlBindsEnvironmentOverrides() throws IOException {
        var defaults = new YamlPropertySourceLoader()
                .load("defaults", new ClassPathResource("application.yaml")).getFirst();
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addLast(defaults))
                .withPropertyValues("AUTH_ACCESS_LIFETIME=2m", "AUTH_FAMILY_LIFETIME=2d")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(AuthProperties.class);
                    assertThat(properties.accessLifetime()).isEqualTo(Duration.ofMinutes(2));
                    assertThat(properties.familyLifetime()).isEqualTo(Duration.ofDays(2));
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthProperties.class)
    static class PropertiesConfiguration {}
}
