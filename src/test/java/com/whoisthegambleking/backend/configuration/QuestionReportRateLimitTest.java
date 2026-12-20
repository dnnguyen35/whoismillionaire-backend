package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.RedisRateLimitService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Real admission filter and Redis service with mocked Redis; no real TTL/atomicity claim. */
class QuestionReportRateLimitTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RedisScript<List> script = mock(RedisScript.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private AuthRateLimitFilter filter;

    @BeforeEach void policy() {
        var minute = new RateLimitProperties.Policy(5, Duration.ofMinutes(1));
        var report = new RateLimitProperties.Policy(10, Duration.ofMinutes(10));
        var settings = new RateLimitProperties("a".repeat(64), null, report, minute, minute, minute, minute, report);
        filter = new AuthRateLimitFilter(new RedisRateLimitService(redis, script, settings), json);
    }
    private MockHttpServletRequest request(String method, String path, String ip) {
        var request = new MockHttpServletRequest(method, path); request.setRemoteAddr(ip); return request;
    }
    private MockHttpServletRequest report() {
        return request("POST", "/api/game-sessions/00000000-0000-0000-0000-000000000001/question-reports", "192.0.2.1");
    }
    private void allowed() { when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(List.of(1L, 9L, 600000L)); }

    @Test void reportUsesSeparateBoundedKeyAndApprovedPolicyAtMaximumNamespaceLength() throws Exception {
        allowed(); var response = new MockHttpServletResponse(); var calls = new AtomicInteger();
        filter.doFilter(report(), response, (req, res) -> calls.incrementAndGet());
        var keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(eq(script), keys.capture(), eq("10"), eq("600000"));
        assertThat(keys.getValue()).hasSize(1);
        assertThat(keys.getValue().getFirst().toString()).matches("a{64}:report:[0-9a-f]{64}").hasSize(136);
        assertThat(calls.get()).isEqualTo(1); assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @ParameterizedTest @CsvSource({"GET,/api/players/me/question-reports", "GET,/api/players/me/question-reports/id",
            "PATCH,/api/admin/question-reports/id/review", "POST,/api/game-sessions/id/open-question"})
    void unrelatedRoutesDoNotConsumeReportQuota(String method, String path) throws Exception {
        var calls = new AtomicInteger(); filter.doFilter(request(method, path, "192.0.2.1"), new MockHttpServletResponse(), (req, res) -> calls.incrementAndGet());
        assertThat(calls.get()).isEqualTo(1); verifyNoInteractions(redis);
    }

    @Test void differentPlayersSessionsAndForwardedHeadersShareTheTrustedIpBucket() throws Exception {
        allowed(); var first = report(); first.addHeader("Authorization", "Bearer first"); first.addHeader("X-Forwarded-For", "198.51.100.1");
        var other = request("POST", "/api/game-sessions/other/question-reports", "192.0.2.1");
        other.addHeader("Authorization", "Bearer second"); other.addHeader("X-Forwarded-For", "198.51.100.2");
        other.addHeader("Forwarded", "for=198.51.100.3");
        filter.doFilter(first, new MockHttpServletResponse(), (req, res) -> {});
        filter.doFilter(other, new MockHttpServletResponse(), (req, res) -> {});
        var keys = ArgumentCaptor.forClass(List.class); verify(redis, times(2)).execute(eq(script), keys.capture(), eq("10"), eq("600000"));
        assertThat(keys.getAllValues().get(0)).isEqualTo(keys.getAllValues().get(1));
    }

    @Test void retriesAndMalformedUnauthenticatedBodiesStillAttemptAdmission() throws Exception {
        allowed(); var first = report(); first.setContent("{broken".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var second = report(); second.setContent("{broken".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        filter.doFilter(first, new MockHttpServletResponse(), (req, res) -> {});
        filter.doFilter(second, new MockHttpServletResponse(), (req, res) -> {});
        verify(redis, times(2)).execute(eq(script), anyList(), eq("10"), eq("600000"));
    }

    @Test void limitedReportStopsChainWithSafe429RetryAfter() throws Exception {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(List.of(0L, 0L, 1234L));
        var calls = new AtomicInteger(); var response = new MockHttpServletResponse();
        filter.doFilter(report(), response, (req, res) -> calls.incrementAndGet());
        assertThat(calls.get()).isZero(); assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("2");
        assertThat(json.readTree(response.getContentAsString()).get("error").get("errorCode").asString()).isEqualTo("RATE_LIMITED");
        verify(redis).execute(eq(script), anyList(), eq("10"), eq("600000"));
    }

    @Test void redisFailureStopsChainWith503WithoutRetryOrLocalFallback() throws Exception {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenThrow(new RedisConnectionFailureException("private fixture host"));
        var response = new MockHttpServletResponse(); var calls = new AtomicInteger();
        filter.doFilter(report(), response, (req, res) -> calls.incrementAndGet());
        assertThat(calls.get()).isZero(); assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isNull();
        assertThat(response.getContentAsString()).contains("RATE_LIMIT_UNAVAILABLE").doesNotContain("private fixture host");
        verify(redis).execute(eq(script), anyList(), eq("10"), eq("600000"));
    }

    @Test void existingLoginStillUsesItsOriginalPolicyAndOperationKey() throws Exception {
        when(redis.execute(eq(script), anyList(), any(Object[].class))).thenReturn(List.of(1L, 4L, 60000L));
        filter.doFilter(request("POST", "/api/auth/login", "192.0.2.1"), new MockHttpServletResponse(), (req, res) -> {});
        var keys = ArgumentCaptor.forClass(List.class); verify(redis).execute(eq(script), keys.capture(), eq("5"), eq("60000"));
        assertThat(keys.getValue().getFirst().toString()).matches("a{64}:login:[0-9a-f]{64}");
    }
}
