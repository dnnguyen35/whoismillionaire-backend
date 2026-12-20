package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.GamblekingBackendApplication;
import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.service.RefreshCredentialService;
import com.whoisthegambleking.backend.service.RefreshTokenIssuanceService;
import com.whoisthegambleking.backend.service.RefreshTokenService;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = {GamblekingBackendApplication.class, RefreshAccessIntegrationTest.FixtureConfiguration.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@MockitoBean(types = StringRedisTemplate.class)
@MockitoSpyBean(types = {RefreshTokenService.class, RefreshTokenRepository.class, AuthCookies.class})
class RefreshAccessIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:refresh-http-" + UUID.randomUUID();
    private static final String PATH = "/api/auth/refresh";
    private static final String REMOTE_ADDRESS = "192.0.2.9";
    private static final Instant NOW = Instant.parse("2026-12-06T15:30:00.123456Z");
    private final MockMvc mvc;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactions;
    private final RefreshTokenService refresh;
    private final RefreshTokenRepository tokens;
    private final RefreshTokenIssuanceService issuance;
    private final RefreshCredentialService credentials;
    private final AuthCookies cookies;
    private final JwtDecoder decoder;
    private final StringRedisTemplate redis;
    private final RedisScript<List> script;
    private final RateLimitProperties limits;
    private final SecurityProperties security;
    private final JsonMapper json = JsonMapper.builder().build();
    private UUID playerId;
    private UUID familyId;
    private String credential;

    @Autowired
    RefreshAccessIntegrationTest(MockMvc mvc, JdbcTemplate jdbc, EntityManager entityManager,
                                 PlatformTransactionManager transactions, RefreshTokenService refresh,
                                 RefreshTokenRepository tokens, RefreshTokenIssuanceService issuance,
                                 RefreshCredentialService credentials, AuthCookies cookies, JwtDecoder decoder,
                                 StringRedisTemplate redis, RedisScript<List> script,
                                 RateLimitProperties limits, SecurityProperties security) {
        this.mvc = mvc;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.transactions = transactions;
        this.refresh = refresh;
        this.tokens = tokens;
        this.issuance = issuance;
        this.credentials = credentials;
        this.cookies = cookies;
        this.decoder = decoder;
        this.redis = redis;
        this.script = script;
        this.limits = limits;
        this.security = security;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean
        @Primary
        Clock refreshHttpClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }

        @Bean
        @Primary
        SecureRandom refreshHttpRandom() {
            return new SecureRandom() {
                private final AtomicInteger sequence = new AtomicInteger();

                @Override
                public void nextBytes(byte[] bytes) {
                    int value = sequence.incrementAndGet();
                    for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (value + i);
                }
            };
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
    }

    @BeforeEach
    void seedDisposableDatabase() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        for (String table : List.of("refresh_tokens", "auth_sessions", "players", "accounts")) jdbc.update("DELETE FROM " + table);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var account = new Account("refresh-http@example.test", "fixture-hash", AccountRole.PLAYER, NOW.minusSeconds(60));
            entityManager.persist(account);
            var player = new Player("HTTP refresh", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
            player.linkAccount(account, NOW.minusSeconds(60));
            entityManager.persist(player);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            entityManager.persist(family);
            entityManager.flush();
            playerId = player.getId();
            familyId = family.getId();
            credential = issuance.issueInitial(playerId, familyId).credential();
        });
        when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenReturn(List.of(1L, 29L, 60000L));
    }

    @Test
    void refreshReturnsOnlySignedAccessDataAndWritesSuccessorCookieAfterCommit() throws Exception {
        var request = authorizedRequest().cookie(new Cookie(cookies.refreshName(), credential))
                .header("X-Forwarded-For", "203.0.113.8").header("Forwarded", "for=203.0.113.8");
        var before = snapshot();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(tokenRows()).hasSize(2);
            assertThat(tokenRows().getFirst().get("USED_AT")).isNotNull();
            return invocation.callRealMethod();
        }).when(cookies).writeRefresh(any(), anyString(), any());
        var result = mvc.perform(request).andExpect(status().isOk())
                .andExpect(jsonPath("$.error").doesNotExist()).andReturn();
        var body = body(result);
        assertThat(body.properties().stream().map(Map.Entry::getKey)).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body.get("data").properties().stream().map(Map.Entry::getKey)).containsExactlyInAnyOrder("accessToken", "expiresAt");
        var jwt = decoder.decode(body.get("data").get("accessToken").asString());
        assertThat(jwt.getSubject()).isEqualTo(playerId.toString());
        assertThat(jwt.getClaimAsString("authSessionId")).isEqualTo(familyId.toString());
        assertThat(jwt.getExpiresAt()).isEqualTo(Instant.parse(body.get("data").get("expiresAt").asString()));
        var replacement = result.getResponse().getCookie(cookies.refreshName());
        assertThat(replacement).isNotNull();
        assertThat(replacement.getValue()).hasSize(43).isNotEqualTo(credential);
        assertThat(replacement.getMaxAge()).isEqualTo(3600);
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(1);
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).contains("Path=/", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Domain=", "Secure");
        assertThat(result.getResponse().getContentAsString()).doesNotContain(credential, replacement.getValue());
        assertThat(tokenRows().get(1).get("CREDENTIAL_HASH")).isEqualTo(credentials.hash(replacement.getValue()));
        var after = snapshot();
        for (String table : before.keySet()) if (!table.equals("refresh_tokens")) assertThat(after.get(table)).isEqualTo(before.get(table));
        assertNoSessionNoStore(result);
        assertOneAdmissionWithTrustedAddress();
    }

    @Test
    void reusedTokenCommitsFamilyRevocationBeforeReturning401AndClearingCookie() throws Exception {
        var successor = refresh.rotate(credential).orElseThrow();
        var request = authorizedRequest().cookie(new Cookie(cookies.refreshName(), credential));
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("SELECT revoked_at FROM auth_sessions WHERE id = ?", OffsetDateTime.class,
                    familyId).toInstant()).isEqualTo(NOW);
            return invocation.callRealMethod();
        }).when(cookies).clearRefresh(any());
        var result = mvc.perform(request).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.errorCode").value("INVALID_REFRESH_TOKEN")).andReturn();
        assertClearedRefreshCookie(result);
        assertThat(tokenRows()).hasSize(2);
        assertThat(refresh.rotate(successor.refreshCredential())).isEmpty();
        assertNoSessionNoStore(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing-with-header", "duplicate", "oversized"})
    void invalidCookieBindingClearsCredentialWithoutCallingRotation(String input) throws Exception {
        var request = authorizedRequest();
        switch (input) {
            case "missing-with-header" -> request.header("X-Refresh-Token", credential);
            case "duplicate" -> request.cookie(new Cookie(cookies.refreshName(), credential), new Cookie(cookies.refreshName(), credential));
            case "oversized" -> request.cookie(new Cookie(cookies.refreshName(), "x".repeat(4096)));
            default -> throw new IllegalArgumentException(input);
        }
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.errorCode").value("INVALID_REFRESH_TOKEN")).andReturn();
        assertClearedRefreshCookie(result);
        verify(refresh, never()).rotate(any());
        assertThat(snapshot()).isEqualTo(before);
        assertNoSessionNoStore(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"body", "query"})
    void bodyAndQueryCredentialInputsAreRejectedWithoutConsumingValidCookie(String input) throws Exception {
        var request = authorizedRequest().cookie(new Cookie(cookies.refreshName(), credential));
        if (input.equals("body")) request.content("{\"refreshToken\":\"" + credential + "\"}");
        else request.queryParam("refreshToken", credential);
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.errorCode").value("INVALID_REQUEST")).andReturn();
        verify(refresh, never()).rotate(any());
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        assertNoSessionNoStore(result);
    }

    @Test
    void csrfDenialHappensAfterOneAdmissionAndBeforeRotationWithoutReplacingCookies() throws Exception {
        var bootstrap = bootstrap();
        var before = snapshot();
        var result = mvc.perform(remotePost().cookie(bootstrap.getResponse().getCookie(cookies.csrfName()),
                        new Cookie(cookies.refreshName(), credential)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN")).andReturn();
        verify(refresh, never()).rotate(any());
        assertOneAdmissionWithTrustedAddress();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        assertNoSessionNoStore(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"limit", "unavailable"})
    void redisDenialPrecedesCsrfBodyValidationAndDbAndNeverChangesCookies(String failure) throws Exception {
        if (failure.equals("limit")) {
            when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenReturn(List.of(0L, 0L, 1234L));
        } else {
            when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenThrow(new QueryTimeoutException("private-redis-fixture"));
        }
        var before = snapshot();
        String origin = security.allowedOrigins().getFirst();
        var result = mvc.perform(remotePost().content("invalid-body").header(HttpHeaders.ORIGIN, origin))
                .andExpect(status().is(failure.equals("limit") ? 429 : 503))
                .andExpect(jsonPath("$.error.errorCode").value(failure.equals("limit") ? "RATE_LIMITED" : "RATE_LIMIT_UNAVAILABLE"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin)).andReturn();
        if (failure.equals("limit")) {
            assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
            assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS)).contains("Retry-After");
        } else assertThat(result.getResponse().getContentAsString()).doesNotContain("private-redis-fixture");
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        verify(refresh, never()).rotate(any());
        assertOneAdmissionWithTrustedAddress();
        assertThat(snapshot()).isEqualTo(before);
        assertNoSessionNoStore(result);
    }

    @Test
    void corsPreflightAndCsrfBootstrapDoNotConsumeRefreshAllowance() throws Exception {
        var bootstrap = bootstrap();
        assertThat(bootstrap.getResponse().getCookie(cookies.csrfName())).isNotNull();
        var preflight = mvc.perform(options(PATH).header(HttpHeaders.ORIGIN, security.allowedOrigins().getFirst())
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "X-CSRF-TOKEN"))
                .andExpect(status().isOk()).andReturn();
        assertThat(preflight.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        verifyNoInteractions(redis, refresh);
    }

    @Test
    void commitFailureReturnsSafe500WithoutWritingOrClearingRefreshCookie() throws Exception {
        var request = authorizedRequest().cookie(new Cookie(cookies.refreshName(), credential));
        var before = snapshot();
        doAnswer(invocation -> {
            var saved = (RefreshToken) invocation.callRealMethod();
            assertThat(tokenRows()).hasSize(2);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    ReflectionTestUtils.setField(saved.getFamily(), "revokedAt", NOW.minusSeconds(120));
                }
            });
            return saved;
        }).when(tokens).saveAndFlush(any());
        var result = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.errorCode").value("INTERNAL_ERROR")).andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        assertNoSessionNoStore(result);
    }

    private MockHttpServletRequestBuilder authorizedRequest() throws Exception {
        var bootstrap = bootstrap();
        return remotePost().cookie(bootstrap.getResponse().getCookie(cookies.csrfName()))
                .header("X-CSRF-TOKEN", body(bootstrap).get("data").get("token").asString());
    }

    private MvcResult bootstrap() throws Exception {
        return mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
    }

    private MockHttpServletRequestBuilder remotePost() {
        return post(PATH).with(request -> { request.setRemoteAddr(REMOTE_ADDRESS); return request; });
    }

    private JsonNode body(MvcResult result) { return json.readTree(result.getResponse().getContentAsByteArray()); }

    private void assertClearedRefreshCookie(MvcResult result) {
        assertThat(result.getResponse().getCookie(cookies.refreshName()).getMaxAge()).isZero();
        assertThat(result.getResponse().getCookie(cookies.refreshName()).getValue()).isEmpty();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(1);
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).contains("HttpOnly", "Path=/", "SameSite=Lax");
    }

    private void assertOneAdmissionWithTrustedAddress() throws Exception {
        var keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(eq(script), keys.capture(), eq(Integer.toString(limits.refresh().limit())),
                eq(Long.toString(limits.refresh().window().toMillis())));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[]{(byte) 192, 0, 2, 9}));
        assertThat(keys.getValue()).containsExactly(limits.namespace() + ":refresh:" + digest);
    }

    private void assertNoSessionNoStore(MvcResult result) {
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID"));
    }

    private List<Map<String, Object>> tokenRows() {
        return jdbc.queryForList("SELECT * FROM refresh_tokens WHERE family_id = ? ORDER BY generation", familyId);
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("accounts", "players", "auth_sessions", "refresh_tokens", "categories", "subcategories",
                "questions", "question_versions", "admin_audit_logs")) {
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }
}
