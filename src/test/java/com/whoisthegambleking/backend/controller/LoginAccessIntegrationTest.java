package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.GamblekingBackendApplication;
import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.service.LoginAuthenticationService;
import com.whoisthegambleking.backend.service.RefreshCredentialService;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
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

@SpringBootTest(classes = {GamblekingBackendApplication.class, LoginAccessIntegrationTest.FixtureConfiguration.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@MockitoBean(types = StringRedisTemplate.class)
@MockitoSpyBean(types = {LoginAuthenticationService.class, RefreshTokenRepository.class, AuthCookies.class})
class LoginAccessIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:login-http-" + UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-06T16:00:00.123456Z");
    private static final String PATH = "/api/auth/login";
    private static final String EMAIL = "login-http@example.test";
    private static final String PASSWORD = " Exact mật khẩu đăng nhập ";
    private final MockMvc mvc;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactions;
    private final PasswordEncoder encoder;
    private final LoginAuthenticationService authentication;
    private final RefreshTokenRepository tokens;
    private final RefreshCredentialService credentials;
    private final AuthCookies cookies;
    private final JwtDecoder decoder;
    private final StringRedisTemplate redis;
    private final RedisScript<List> script;
    private final RateLimitProperties limits;
    private final AuthProperties auth;
    private final SecurityProperties security;
    private final JsonMapper json = JsonMapper.builder().build();
    private UUID playerId;

    @Autowired
    LoginAccessIntegrationTest(MockMvc mvc, JdbcTemplate jdbc, EntityManager entityManager,
                               PlatformTransactionManager transactions, PasswordEncoder encoder,
                               LoginAuthenticationService authentication, RefreshTokenRepository tokens,
                               RefreshCredentialService credentials, AuthCookies cookies, JwtDecoder decoder,
                               StringRedisTemplate redis, RedisScript<List> script, RateLimitProperties limits,
                               AuthProperties auth, SecurityProperties security) {
        this.mvc = mvc;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.transactions = transactions;
        this.encoder = encoder;
        this.authentication = authentication;
        this.tokens = tokens;
        this.credentials = credentials;
        this.cookies = cookies;
        this.decoder = decoder;
        this.redis = redis;
        this.script = script;
        this.limits = limits;
        this.auth = auth;
        this.security = security;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean
        @Primary
        Clock loginHttpClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }

        @Bean
        @Primary
        SecureRandom loginHttpRandom() {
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
    static void isolatedDatabase(DynamicPropertyRegistry registry) { registry.add("spring.datasource.url", () -> DATABASE_URL); }

    @BeforeEach
    void seedDisposableDatabase() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        for (String table : List.of("refresh_tokens", "auth_sessions", "players", "accounts")) jdbc.update("DELETE FROM " + table);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var account = new Account(EMAIL, encoder.encode(PASSWORD), AccountRole.PLAYER, NOW.minusSeconds(60));
            entityManager.persist(account);
            var player = new Player("Login HTTP", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
            player.linkAccount(account, NOW.minusSeconds(60));
            entityManager.persist(player);
            playerId = player.getId();
        });
        when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenReturn(List.of(1L, 4L, 60000L));
    }

    @Test
    void loginCommitsFamilyAndHashBeforeCookieThenReturnsOnlyAllowedProfileAndSignedAccessFields() throws Exception {
        String origin = security.allowedOrigins().getFirst();
        mvc.perform(options(PATH).header(HttpHeaders.ORIGIN, origin).header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type,X-CSRF-TOKEN"))
                .andExpect(status().isOk());
        verifyNoInteractions(redis, authentication);
        var request = authorizedRequest().header(HttpHeaders.ORIGIN, origin)
                .header("X-Forwarded-For", "203.0.113.7")
                .content(json.writeValueAsString(Map.of("email", " LOGIN-HTTP@EXAMPLE.TEST ", "password", PASSWORD)));
        var before = snapshot();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class)).isEqualTo(1);
            return invocation.callRealMethod();
        }).when(cookies).writeRefresh(any(), anyString(), any());
        var result = mvc.perform(request).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(jsonPath("$.error").doesNotExist()).andReturn();
        var data = body(result).get("data");
        assertThat(data.properties().stream().map(Map.Entry::getKey)).containsExactlyInAnyOrder(
                "player", "authSessionId", "sessionExpiresAt", "accessToken", "accessTokenExpiresAt");
        assertThat(data.get("player").properties().stream().map(Map.Entry::getKey)).containsExactlyInAnyOrder(
                "playerId", "nickname", "avatarCode", "createdAt", "updatedAt");
        assertThat(data.get("player").get("playerId").asString()).isEqualTo(playerId.toString());
        var jwt = decoder.decode(data.get("accessToken").asString());
        assertThat(jwt.getSubject()).isEqualTo(playerId.toString());
        assertThat(jwt.getClaimAsString("authSessionId")).isEqualTo(data.get("authSessionId").asString());
        assertThat(jwt.getExpiresAt()).isEqualTo(Instant.parse(data.get("accessTokenExpiresAt").asString()));
        var replacement = result.getResponse().getCookie(cookies.refreshName());
        assertThat(replacement).isNotNull();
        assertThat(replacement.getMaxAge()).isEqualTo((int) auth.familyLifetime().toSeconds());
        assertThat(replacement.isHttpOnly()).isTrue();
        assertThat(replacement.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(result.getResponse().getCookie(cookies.csrfName()).getMaxAge()).isZero();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(2);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(PASSWORD, EMAIL, replacement.getValue(), "passwordHash");
        var stored = jdbc.queryForMap("SELECT * FROM refresh_tokens");
        assertThat(stored.get("CREDENTIAL_HASH")).isEqualTo(credentials.hash(replacement.getValue()));
        assertThat(stored.get("GENERATION")).isEqualTo(0L);
        assertThat(stored.get("FAMILY_ID").toString()).isEqualTo(data.get("authSessionId").asString());
        var after = snapshot();
        for (String table : before.keySet()) if (!List.of("auth_sessions", "refresh_tokens").contains(table)) {
            assertThat(after.get(table)).isEqualTo(before.get(table));
        }
        assertOneLoginAdmission();
        assertNoSessionNoStore(result);
    }

    @Test
    void wrongPasswordReturnsGeneric401WithoutChangingExistingCookiesOrRows() throws Exception {
        var request = authorizedRequest().cookie(new Cookie(cookies.refreshName(), "existing-fixture"))
                .content(json.writeValueAsString(Map.of("email", EMAIL, "password", "wrong-fixture")));
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.errorCode").value("INVALID_CREDENTIALS")).andReturn();
        assertFailurePreserves(result, before);
        assertOneLoginAdmission();
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown-role", "numeric-password", "duplicate-password", "trailing-object", "missing-password"})
    void strictBindingAndValidationRejectBeforeAuthenticationButStillConsumeQuota(String input) throws Exception {
        String valid = json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD));
        String payload = switch (input) {
            case "unknown-role" -> valid.substring(0, valid.length() - 1) + ",\"role\":\"ADMIN\"}";
            case "numeric-password" -> "{\"email\":\"" + EMAIL + "\",\"password\":123}";
            case "duplicate-password" -> valid.substring(0, valid.length() - 1) + ",\"password\":\"duplicate\"}";
            case "trailing-object" -> valid + " {}";
            case "missing-password" -> "{\"email\":\"" + EMAIL + "\"}";
            default -> throw new IllegalArgumentException(input);
        };
        var request = authorizedRequest().content(payload);
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode")
                .value(input.equals("missing-password") ? "VALIDATION_ERROR" : "INVALID_REQUEST")).andReturn();
        verify(authentication, never()).authenticate(any(), any());
        assertFailurePreserves(result, before);
        assertOneLoginAdmission();
    }

    @Test
    void csrfRejectionPrecedesMalformedBodyAndPasswordHashingAfterOneAdmission() throws Exception {
        var bootstrap = mvc.perform(get("/api/auth/csrf")).andReturn();
        var before = snapshot();
        var result = mvc.perform(remotePost().cookie(bootstrap.getResponse().getCookie(cookies.csrfName())).content("invalid-json"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN")).andReturn();
        verify(authentication, never()).authenticate(any(), any());
        assertFailurePreserves(result, before);
        assertOneLoginAdmission();
    }

    @ParameterizedTest
    @ValueSource(strings = {"limit", "unavailable"})
    void redisDenialPrecedesCsrfBindingAndHashingWithoutChangingCookies(String failure) throws Exception {
        if (failure.equals("limit")) when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenReturn(List.of(0L, 0L, 1200L));
        else when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenThrow(new QueryTimeoutException("private-redis-fixture"));
        var before = snapshot();
        var result = mvc.perform(remotePost().content("invalid-json"))
                .andExpect(status().is(failure.equals("limit") ? 429 : 503))
                .andExpect(jsonPath("$.error.errorCode").value(failure.equals("limit") ? "RATE_LIMITED" : "RATE_LIMIT_UNAVAILABLE")).andReturn();
        if (failure.equals("limit")) assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("private-redis-fixture");
        verify(authentication, never()).authenticate(any(), any());
        assertFailurePreserves(result, before);
        assertOneLoginAdmission();
    }

    @Test
    void failureAfterInitialHashFlushRollsBackNewLoginFamilyAndEmitsNoCookie() throws Exception {
        var request = authorizedRequest().content(validBody());
        var before = snapshot();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class)).isEqualTo(1);
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }).when(tokens).saveAndFlush(any());
        var result = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.errorCode").value("INTERNAL_ERROR")).andReturn();
        assertFailurePreserves(result, before);
    }

    @Test
    void lateCommitFailureCannotSendRefreshCookieOrClearCsrfCookie() throws Exception {
        var request = authorizedRequest().content(validBody());
        var before = snapshot();
        doAnswer(invocation -> {
            var saved = (RefreshToken) invocation.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    ReflectionTestUtils.setField(saved.getFamily(), "revokedAt", NOW.minusSeconds(1));
                }
            });
            return saved;
        }).when(tokens).saveAndFlush(any());
        var result = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.errorCode").value("INTERNAL_ERROR")).andReturn();
        assertFailurePreserves(result, before);
    }

    private String validBody() { return json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD)); }

    private MockHttpServletRequestBuilder authorizedRequest() throws Exception {
        var bootstrap = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        return remotePost().cookie(bootstrap.getResponse().getCookie(cookies.csrfName()))
                .header("X-CSRF-TOKEN", body(bootstrap).get("data").get("token").asString());
    }

    private MockHttpServletRequestBuilder remotePost() {
        return post(PATH).contentType(MediaType.APPLICATION_JSON)
                .with(request -> { request.setRemoteAddr("192.0.2.9"); return request; });
    }

    private JsonNode body(MvcResult result) { return json.readTree(result.getResponse().getContentAsByteArray()); }

    private void assertFailurePreserves(MvcResult result, Map<String, List<Map<String, Object>>> before) {
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        assertNoSessionNoStore(result);
    }

    private void assertNoSessionNoStore(MvcResult result) {
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID"));
    }

    private void assertOneLoginAdmission() throws Exception {
        var keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(eq(script), keys.capture(), eq(Integer.toString(limits.login().limit())),
                eq(Long.toString(limits.login().window().toMillis())));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[]{(byte) 192, 0, 2, 9}));
        assertThat(keys.getValue()).containsExactly(limits.namespace() + ":login:" + digest);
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
