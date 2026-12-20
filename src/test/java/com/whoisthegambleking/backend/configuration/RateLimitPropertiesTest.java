package com.whoisthegambleking.backend.configuration;

import io.lettuce.core.ClientOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

class RateLimitPropertiesTest {
    private final ApplicationContextRunner runner;

    RateLimitPropertiesTest() throws IOException {
        var defaults = new YamlPropertySourceLoader().load("application-defaults", new ClassPathResource("application.yaml")).getFirst();
        runner = new ApplicationContextRunner()
                .withInitializer(context -> {
                    var sources = context.getEnvironment().getPropertySources();
                    sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                    sources.addLast(defaults);
                })
                .withUserConfiguration(RateLimitConfiguration.class);
    }

    @Test
    void scriptBeanLoadsClasspathResourceAndDeclaresRedisListReplyWithoutExecutingIt() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasBean("rateLimitScript").hasBean("pendingSignupScript");
            var script = context.getBean(org.springframework.data.redis.core.script.RedisScript.class);
            assertThat(script).isSameAs(context.getBean("rateLimitScript"));
            var pending = context.getBean("pendingSignupScript", org.springframework.data.redis.core.script.RedisScript.class);
            assertThat(pending.getResultType()).isEqualTo(java.util.List.class);
            assertThat(pending.getSha1()).matches("[0-9a-f]{40}");
            assertThat(script.getResultType()).isEqualTo(java.util.List.class);
            assertThat(script.getScriptAsString()).isNotBlank();
            assertThat(script.getSha1()).matches("[0-9a-f]{40}");
        });
    }

    @Test
    void bindsDefaultsAndIndependentPolicyBucketsWithoutRedis() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(RateLimitProperties.class);
            var properties = context.getBean(RateLimitProperties.class);
            assertThat(properties.namespace()).isEqualTo("gambleking:dev:rate");
            assertThat(properties.guest().limit()).isEqualTo(10);
            assertThat(properties.guest().window()).isEqualTo(Duration.ofMinutes(10));
            assertThat(properties.login().limit()).isEqualTo(5);
            assertThat(properties.login().window()).isEqualTo(Duration.ofMinutes(1));
            assertThat(properties.refresh().limit()).isEqualTo(30);
            assertThat(properties.refresh().window()).isEqualTo(Duration.ofMinutes(1));
            assertThat(properties.passwordReset().limit()).isEqualTo(3);
            assertThat(properties.passwordReset().window()).isEqualTo(Duration.ofMinutes(15));
            assertThat(properties.questionReport().limit()).isEqualTo(10);
            assertThat(properties.questionReport().window()).isEqualTo(Duration.ofMinutes(10));
            assertThat(properties.redis().host()).isEqualTo("localhost");
            assertThat(properties.redis().port()).isEqualTo(6379);
            assertThat(properties.redis().connectTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(properties.redis().commandTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(properties.redis().requestQueueSize()).isEqualTo(1024);
            assertThat(properties.redis().sslEnabled()).isFalse();
        });
    }

    @ParameterizedTest(name = "reject {0}={1}")
    @CsvSource(delimiter = '|', value = {
            "namespace|BadName", "namespace|bad space", "namespace|bad{slot}", "namespace|''",
            "question-report.limit|0", "question-report.window|0s", "guest.limit|0", "login.limit|0", "refresh.limit|0", "password-reset.limit|0",
            "guest.limit|1000001", "guest.window|0s", "login.window|0s", "refresh.window|0s",
            "password-reset.window|0s", "guest.window|25h", "guest.window|bad-duration",
            "redis.host|''", "redis.host|redis://localhost", "redis.port|0", "redis.port|65536",
            "redis.database|-1", "redis.database|16", "redis.connect-timeout|0ms", "redis.connect-timeout|11s",
            "redis.command-timeout|0ms", "redis.command-timeout|11s", "redis.request-queue-size|0",
            "redis.request-queue-size|10001", "redis.io-threads|1", "redis.io-threads|17",
            "redis.computation-threads|1", "redis.computation-threads|17"
    })
    void rejectsInvalidLimitsNamespacesAndConnectionSettings(String field, String value) {
        runner.withPropertyValues("app.rate-limit." + field + "=" + value).run(context ->
                assertThat(context).hasFailed());
    }

    @Test
    void rejectsOversizedNamespace() {
        runner.withPropertyValues("app.rate-limit.namespace=" + "a".repeat(65)).run(context ->
                assertThat(context).hasFailed());
    }

    @Test
    void bindsOverridesAndValidExtremes() {
        runner.withPropertyValues("app.rate-limit.namespace=gambleking:staging:rate",
                "app.rate-limit.guest.limit=1", "app.rate-limit.guest.window=1s",
                "app.rate-limit.login.limit=1000000", "app.rate-limit.login.window=24h",
                "app.rate-limit.redis.port=65535", "app.rate-limit.redis.database=15",
                "app.rate-limit.redis.connect-timeout=1ms", "app.rate-limit.redis.command-timeout=10s",
                "app.rate-limit.redis.request-queue-size=10000", "app.rate-limit.redis.io-threads=16")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(RateLimitProperties.class);
                    assertThat(properties.namespace()).isEqualTo("gambleking:staging:rate");
                    assertThat(properties.guest().window()).isEqualTo(Duration.ofSeconds(1));
                    assertThat(properties.login().limit()).isEqualTo(1_000_000);
                    assertThat(properties.login().window()).isEqualTo(Duration.ofDays(1));
                    assertThat(properties.redis().connectTimeout()).isEqualTo(Duration.ofMillis(1));
                    assertThat(properties.redis().commandTimeout()).isEqualTo(Duration.ofSeconds(10));
                    assertThat(properties.redis().requestQueueSize()).isEqualTo(10_000);
                    assertThat(properties.redis().ioThreads()).isEqualTo(16);
                });
    }

    @Test
    void environmentPlaceholdersBindWithoutHardcodedCredentialsAndRedactSecrets() {
        runner.withPropertyValues("REDIS_HOST=redis.example.test", "REDIS_PORT=6380", "REDIS_DATABASE=2",
                "REDIS_USERNAME=test-fixture-user", "REDIS_PASSWORD=test-fixture-password",
                "REDIS_SSL_ENABLED=true", "RATE_LIMIT_NAMESPACE=gambleking:test:rate",
                "RATE_LIMIT_GUEST_LIMIT=7", "RATE_LIMIT_GUEST_WINDOW=3m",
                "RATE_LIMIT_QUESTION_REPORT_LIMIT=11", "RATE_LIMIT_QUESTION_REPORT_WINDOW=2m")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(RateLimitProperties.class);
                    assertThat(properties.redis().host()).isEqualTo("redis.example.test");
                    assertThat(properties.redis().port()).isEqualTo(6380);
                    assertThat(properties.redis().database()).isEqualTo(2);
                    assertThat(properties.redis().username()).isEqualTo("test-fixture-user");
                    assertThat(properties.redis().password()).isEqualTo("test-fixture-password");
                    assertThat(properties.redis().sslEnabled()).isTrue();
                    assertThat(properties.guest().limit()).isEqualTo(7);
                    assertThat(properties.guest().window()).isEqualTo(Duration.ofMinutes(3));
                    assertThat(properties.questionReport().limit()).isEqualTo(11);
                    assertThat(properties.questionReport().window()).isEqualTo(Duration.ofMinutes(2));
                    assertThat(properties.toString()).doesNotContain("test-fixture-password", "test-fixture-user");
                });
    }

    @Test
    void testProfileSuppliesMockFactoryAndExcludesRealClientResources() {
        runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
                .withUserConfiguration(RedisConnectionConfiguration.class, OfflineRedisConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(org.springframework.data.redis.connection.RedisConnectionFactory.class);
                    var factory = context.getBean(org.springframework.data.redis.connection.RedisConnectionFactory.class);
                    assertThat(mockingDetails(factory).isMock()).isTrue();
                    assertThat(context).doesNotHaveBean(io.lettuce.core.resource.ClientResources.class);
                    verifyNoInteractions(factory);
                });
    }

    @Test
    void productionRequiresExplicitRedisHostAndNamespace() throws IOException {
        var production = new YamlPropertySourceLoader().load("production", new ClassPathResource("application-prod.yaml")).getFirst();
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(production))
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void productionUsesProvidedHostAndNamespaceAndDefaultsToTls() throws IOException {
        var production = new YamlPropertySourceLoader().load("production", new ClassPathResource("application-prod.yaml")).getFirst();
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(production))
                .withPropertyValues("REDIS_HOST=prod.example.test", "RATE_LIMIT_NAMESPACE=gambleking:prod:rate")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(RateLimitProperties.class);
                    assertThat(properties.redis().host()).isEqualTo("prod.example.test");
                    assertThat(properties.namespace()).isEqualTo("gambleking:prod:rate");
                    assertThat(properties.redis().sslEnabled()).isTrue();
                });
    }

    @Test
    void bootStringTemplateUsesOfflineFactoryWithoutOpeningAConnection() {
        runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
                .withUserConfiguration(RedisConnectionConfiguration.class, OfflineRedisConfiguration.class)
                .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(org.springframework.data.redis.core.StringRedisTemplate.class);
                    var factory = context.getBean(org.springframework.data.redis.connection.RedisConnectionFactory.class);
                    var template = context.getBean(org.springframework.data.redis.core.StringRedisTemplate.class);
                    assertThat(template.getConnectionFactory()).isSameAs(factory);
                    assertThat(mockingDetails(factory).isMock()).isTrue();
                    verify(factory, never()).getConnection();
                });
    }

    @ParameterizedTest
    @CsvSource({"false", "true"})
    void constructsBoundedLettuceSettingsWithoutOpeningAConnection(boolean ssl) {
        runner.withPropertyValues("app.rate-limit.redis.host=redis.example.test",
                "app.rate-limit.redis.port=6380", "app.rate-limit.redis.database=2",
                "app.rate-limit.redis.username=test-fixture-user", "app.rate-limit.redis.password=test-fixture-password",
                "app.rate-limit.redis.ssl-enabled=" + ssl).run(context -> {
            var properties = context.getBean(RateLimitProperties.class);
            var configuration = new RedisConnectionConfiguration();
            var resources = configuration.rateLimitClientResources(properties);
            // Direct construction, no factory lifecycle/start/getConnection: no socket/DNS.
            var factory = configuration.redisConnectionFactory(properties, resources);
            try {
                assertThat(factory.getHostName()).isEqualTo("redis.example.test");
                assertThat(factory.getPort()).isEqualTo(6380);
                assertThat(factory.getDatabase()).isEqualTo(2);
                assertThat(factory.getStandaloneConfiguration().getUsername()).isEqualTo("test-fixture-user");
                assertThat(factory.getStandaloneConfiguration().getPassword().get()).isEqualTo("test-fixture-password".toCharArray());
                var client = factory.getClientConfiguration();
                assertThat(client.isUseSsl()).isEqualTo(ssl);
                assertThat(client.getCommandTimeout()).isEqualTo(Duration.ofSeconds(2));
                var options = client.getClientOptions().orElseThrow();
                assertThat(options.getRequestQueueSize()).isEqualTo(1024);
                assertThat(options.getDisconnectedBehavior()).isEqualTo(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
                assertThat(options.getSocketOptions().getConnectTimeout()).isEqualTo(Duration.ofSeconds(2));
                assertThat(resources.ioThreadPoolSize()).isEqualTo(2);
                assertThat(resources.computationThreadPoolSize()).isEqualTo(2);
                assertThat(factory.getEagerInitialization()).isFalse();
            } finally {
                resources.shutdown().get(5, TimeUnit.SECONDS);
            }
        });
    }
}
