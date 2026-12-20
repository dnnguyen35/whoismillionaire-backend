package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.RateLimitOperation;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.exception.RateLimitExceededException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.SerializationException;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RedisRateLimitServiceTest {
    @Mock private StringRedisTemplate redis;
    @Captor private ArgumentCaptor<List<String>> keys;
    @Mock private RedisScript<List> script;
    private RedisRateLimitService service;

    @BeforeEach
    void setUp() { service = new RedisRateLimitService(redis, script, properties("gambleking:test:rate")); }

    @Test
    void admittedRequestUsesOneScriptWithBoundedDigestKeyAndStringArguments() {
        reply(List.of(1L, 9L, 600000L));
        var result = service.requireAllowance(RateLimitOperation.GUEST, "192.0.2.1");
        assertThat(result.remaining()).isEqualTo(9);
        assertThat(result.resetAfterSeconds()).isEqualTo(600);
        verify(redis).execute(eq(script), keys.capture(), eq("10"), eq("600000"));
        assertThat(keys.getValue()).singleElement().satisfies(key -> {
            assertThat(key).matches("gambleking:test:rate:guest:[0-9a-f]{64}");
            assertThat(key).doesNotContain("192.0.2.1").hasSize(91);
        });
        verifyNoMoreInteractions(redis);
    }

    @ParameterizedTest
    @CsvSource({"GUEST,10,600000,guest", "LOGIN,5,60000,login", "REFRESH,30,60000,refresh",
            "REGISTER,5,600000,register", "PASSWORD_RESET,3,900000,password-reset", "QUESTION_REPORT,10,600000,report"})
    void selectsEachAllowlistedPolicyAndIsolatedOperationKey(RateLimitOperation operation, int limit, long window, String label) {
        reply(List.of(1L, (long) limit - 1, window));
        var result = service.requireAllowance(operation, "::1");
        assertThat(result.remaining()).isEqualTo(limit - 1);
        assertThat(result.resetAfterSeconds()).isEqualTo(window / 1000);
        verify(redis).execute(eq(script), keys.capture(), eq(Integer.toString(limit)), eq(Long.toString(window)));
        assertThat(keys.getValue().getFirst()).startsWith("gambleking:test:rate:" + label + ":");
    }

    @Test
    void largestNamespaceAndPolicyProduceAtMost144KeyCharacters() {
        reply(List.of(1L, 2L, 900000L));
        new RedisRateLimitService(redis, script, properties("a".repeat(64)))
                .requireAllowance(RateLimitOperation.PASSWORD_RESET, "::1");
        verify(redis).execute(eq(script), keys.capture(), eq("3"), eq("900000"));
        assertThat(keys.getValue()).singleElement().satisfies(key -> assertThat(key).hasSize(144));
    }

    @Test
    void largestWindowReturnsBoundedRetryAfterWithoutOverflow() {
        var base = properties("gambleking:test:rate");
        var properties = new RateLimitProperties(base.namespace(), base.redis(),
                new RateLimitProperties.Policy(1, Duration.ofDays(1)), base.login(), base.refresh(), base.register(), base.passwordReset(), base.questionReport());
        reply(List.of(0L, 0L, 86400000L));
        assertThatThrownBy(() -> new RedisRateLimitService(redis, script, properties)
                .requireAllowance(RateLimitOperation.GUEST, "127.0.0.1"))
                .isInstanceOf(RateLimitExceededException.class).satisfies(error ->
                        assertThat(((RateLimitExceededException) error).getRetryAfterSeconds()).isEqualTo(86400));
        verify(redis).execute(eq(script), anyList(), eq("1"), eq("86400000"));
    }

    @Test
    void finalAllowedRequestWithZeroRemainingIsStillAdmitted() {
        reply(List.of(1L, 0L, 1234L));
        var result = service.requireAllowance(RateLimitOperation.GUEST, "127.0.0.1");
        assertThat(result.remaining()).isZero();
        assertThat(result.resetAfterSeconds()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"1,1", "999,1", "1000,1", "1001,2", "600000,600"})
    void deniedRequestReturns429WithCeilingRetryAfterAndDoesNotRetryRedis(long ttl, long seconds) {
        reply(List.of(0L, 0L, ttl));
        assertThatThrownBy(() -> service.requireAllowance(RateLimitOperation.GUEST, "127.0.0.1"))
                .isInstanceOf(RateLimitExceededException.class).satisfies(error -> {
                    var exception = (RateLimitExceededException) error;
                    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.RATE_LIMITED);
                    assertThat(exception.getStatus().value()).isEqualTo(429);
                    assertThat(exception.getRetryAfterSeconds()).isEqualTo(seconds);
                });
        verify(redis).execute(eq(script), anyList(), eq("10"), eq("600000"));
        verifyNoMoreInteractions(redis);
    }

    @ParameterizedTest
    @MethodSource("malformedReplies")
    void malformedOrCorruptResultFailsClosedWith503(Object raw) {
        reply(raw);
        assertUnavailable(() -> service.requireAllowance(RateLimitOperation.GUEST, "127.0.0.1"));
        verify(redis).execute(eq(script), anyList(), eq("10"), eq("600000"));
        verifyNoMoreInteractions(redis);
    }

    static Stream<Arguments> malformedReplies() {
        return Stream.of(null, "bad-reply", List.of(), List.of(1L, 9L), List.of(1L, 9L, 1000L, 1L),
                Arrays.asList(null, 9L, 1000L), Arrays.asList(1L, null, 1000L), Arrays.asList(1L, 9L, null),
                List.of(1, 9L, 1000L), List.of(1L, 9.0, 1000L), List.of(1L, 9L, "1000"),
                List.of(1L, 9L, -2L), List.of(1L, 9L, -1L), List.of(1L, 9L, 0L),
                List.of(1L, 9L, 600001L), List.of(1L, 9L, Long.MAX_VALUE), List.of(1L, -1L, 1000L),
                List.of(1L, 10L, 1000L), List.of(2L, 0L, 1000L), List.of(-1L, 0L, 0L),
                List.of(0L, 1L, 1000L)).map(value -> Arguments.of((Object) value));
    }

    @ParameterizedTest
    @MethodSource("redisFailures")
    void redisBoundaryFailuresAre503WithoutSecretsOrAutomaticRetry(RuntimeException failure) {
        when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenThrow(failure);
        assertUnavailable(() -> service.requireAllowance(RateLimitOperation.LOGIN, "127.0.0.1"));
        verify(redis).execute(eq(script), anyList(), eq("5"), eq("60000"));
        verifyNoMoreInteractions(redis);
    }

    static Stream<Arguments> redisFailures() {
        return Stream.of(new RedisConnectionFailureException("redis://user:private-secret@host"),
                new QueryTimeoutException("private-secret: ambiguous command timeout"),
                new RedisSystemException("ERR script/private-secret/OOM", new IllegalStateException("private cause")),
                new SerializationException("private-secret deserialization failure"))
                .map(error -> Arguments.of((Object) error));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"192.0.2.1|192.000.002.001",
            "2001:db8::1|2001:0DB8:0000:0:0:0:0:1", "192.0.2.1|::ffff:192.0.2.1",
            "192.0.2.1|::FFFF:c000:201", "fe80::1|fe80:0:0:0:0:0:0:1%eth0"})
    void equivalentNumericAddressesShareTheSameKeyWithoutDns(String first, String second) {
        reply(List.of(1L, 9L, 1000L));
        service.requireAllowance(RateLimitOperation.GUEST, first);
        service.requireAllowance(RateLimitOperation.GUEST, second);
        verify(redis, times(2)).execute(eq(script), keys.capture(), eq("10"), eq("600000"));
        assertThat(keys.getAllValues().getFirst()).isEqualTo(keys.getAllValues().getLast());
    }

    @Test
    void differentAddressesAndNamespacesDoNotShareKeys() {
        reply(List.of(1L, 9L, 1000L));
        service.requireAllowance(RateLimitOperation.GUEST, "192.0.2.1");
        service.requireAllowance(RateLimitOperation.GUEST, "192.0.2.2");
        new RedisRateLimitService(redis, script, properties("gambleking:other:rate"))
                .requireAllowance(RateLimitOperation.GUEST, "192.0.2.1");
        verify(redis, times(3)).execute(eq(script), keys.capture(), eq("10"), eq("600000"));
        assertThat(keys.getAllValues()).doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"localhost", "example.test", "127.1", "256.0.0.1", "1.2.3.-1", " 127.0.0.1",
            "127.0.0.1 ", "1.2.3.4,5.6.7.8", "192.0.2.1:80", "[::1]", "::bad::", "::1%",
            "::1%bad@scope", "::1%abcdefghijklmnopq", "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyzabcdefghijklm"})
    void rejectsUntrustedNonLiteralOrUnboundedAddressesBeforeRedis(String address) {
        assertThatThrownBy(() -> service.requireAllowance(RateLimitOperation.GUEST, address))
                .isInstanceOf(AppException.class).satisfies(error ->
                        assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST));
        verifyNoInteractions(redis);
    }

    @Test
    void nullOperationFailsBeforeRedis() {
        assertThatThrownBy(() -> service.requireAllowance(null, "127.0.0.1"))
                .isInstanceOf(AppException.class).satisfies(error ->
                        assertThat(((AppException) error).getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST));
        verifyNoInteractions(redis);
    }

    private void reply(Object value) {
        when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenAnswer(call -> value);
    }

    private void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOf(AppException.class).satisfies(error -> {
            var exception = (AppException) error;
            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.RATE_LIMIT_UNAVAILABLE);
            assertThat(exception.getStatus().value()).isEqualTo(503);
            assertThat(exception.getMessage()).isEqualTo(ErrorCode.RATE_LIMIT_UNAVAILABLE.getMessage());
            assertThat(exception.getMessage()).doesNotContain("private", "redis://", "OOM");
            assertThat(exception.getCause()).isNull();
        });
    }

    private RateLimitProperties properties(String namespace) {
        var redisSettings = new RateLimitProperties.Redis("localhost", 6379, 0, "", "", false,
                Duration.ofSeconds(2), Duration.ofSeconds(2), 1024, 2, 2);
        return new RateLimitProperties(namespace, redisSettings,
                new RateLimitProperties.Policy(10, Duration.ofMinutes(10)),
                new RateLimitProperties.Policy(5, Duration.ofMinutes(1)),
                new RateLimitProperties.Policy(30, Duration.ofMinutes(1)),
                new RateLimitProperties.Policy(5, Duration.ofMinutes(10)),
                new RateLimitProperties.Policy(3, Duration.ofMinutes(15)),
                new RateLimitProperties.Policy(10, Duration.ofMinutes(10)));
    }
}
