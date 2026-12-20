package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.service.AudioValidationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Clock;
import java.time.ZoneOffset;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ACCESS;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.SECRET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.ENDPOINT;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.BUCKET;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.NOW;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;

class AudioStorageConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                var sources = context.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            }).withUserConfiguration(R2AudioConfiguration.class,ValidationConfiguration.class)
            .withBean(Clock.class,() -> Clock.fixed(NOW,ZoneOffset.UTC));

    private ApplicationContextRunner enabled() {
        return runner.withPropertyValues("app.audio-storage.enabled=true","app.audio-storage.endpoint=" + ENDPOINT,
                "app.audio-storage.bucket=" + BUCKET,"app.audio-storage.access-key-id=" + ACCESS,"app.audio-storage.secret-access-key=" + SECRET);
    }

    @Test void disabledDefaultsDoNotCreateClientsOrFindAmbientAwsCredentials() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(S3Client.class).doesNotHaveBean(S3Presigner.class).doesNotHaveBean(R2AudioStorage.class);
            assertThat(context.getBean(AudioStorageProperties.class).serverMaxBytes()).isEqualTo(20971520);
        });
    }

    @Test void enabledConfigBuildsExplicitOfflineClientsAndRedactsCredentials() {
        enabled().run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(S3Client.class).hasSingleBean(S3Presigner.class).hasSingleBean(R2AudioStorage.class);
            assertThat(context.getBean(S3Client.class).serviceClientConfiguration().endpointOverride()).contains(properties().endpointUri());
            assertThat(context.getBean(AudioStorageProperties.class).toString()).doesNotContain(ACCESS,SECRET,ENDPOINT);
        });
    }

    @ParameterizedTest
    @ValueSource(strings={"eu","fedramp"})
    void jurisdictionEndpointsUseTheDocumentedHostOrder(String jurisdiction) {
        String endpoint = ENDPOINT.replace(".r2.","." + jurisdiction + ".r2.");
        enabled().withPropertyValues("app.audio-storage.endpoint=" + endpoint).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(S3Client.class).serviceClientConfiguration().endpointOverride())
                    .contains(java.net.URI.create(endpoint));
        });
    }

    @Test void enabledWithoutDeploymentValuesFailsClearly() {
        runner.withPropertyValues("app.audio-storage.enabled=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("R2_ENDPOINT");
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter='|',value={"endpoint|https://public.example.test", "endpoint|https://user:private@account.r2.cloudflarestorage.com",
            "endpoint|https://account.r2.cloudflarestorage.com?signature=private", "bucket|other/path", "secret-access-key|",
            "server-max-bytes|20971519", "upload-url-ttl|16m", "preview-url-ttl|6m", "validation-timeout|0s", "read-timeout|31s"})
    void enabledRejectsUnsafeLocationsMissingSecretsAndUnboundedResourceSettings(String field,String value) {
        enabled().withPropertyValues("app.audio-storage." + field + "=" + (value == null ? "" : value))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test void applicationYamlUsesDeploymentEnvOverridesWithoutNetworkCalls() throws Exception {
        var yaml = new YamlPropertySourceLoader().load("defaults",new ClassPathResource("application.yaml")).getFirst();
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addLast(yaml))
                .withPropertyValues("R2_ENABLED=true","R2_ENDPOINT=" + ENDPOINT,"R2_BUCKET=" + BUCKET,
                        "R2_ACCESS_KEY_ID=" + ACCESS,"R2_SECRET_ACCESS_KEY=" + SECRET,"AUDIO_SERVER_MAX_BYTES=41943040")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(R2AudioStorage.class);
                    assertThat(context.getBean(AudioStorageProperties.class).serverMaxBytes()).isEqualTo(41943040);
                });
    }

    @Test void testProfileKeepsR2DisabledEvenWhenDeploymentEnvEnablesIt() throws Exception {
        var loader = new YamlPropertySourceLoader();
        var defaults = loader.load("defaults",new ClassPathResource("application.yaml")).getFirst();
        var test = loader.load("test",new ClassPathResource("application-test.yaml")).getFirst();
        runner.withInitializer(context -> {
            var sources = context.getEnvironment().getPropertySources();
            sources.addLast(defaults); sources.addFirst(test);
        }).withPropertyValues("R2_ENABLED=true").run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(S3Client.class).doesNotHaveBean(R2AudioStorage.class));
    }

    @Configuration(proxyBeanMethods=false)
    @Import(AudioValidationService.class)
    static class ValidationConfiguration {}
}
