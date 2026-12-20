package com.whoisthegambleking.backend.controller;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.GamblekingBackendApplication;
import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.AuthProperties;
import com.whoisthegambleking.backend.configuration.RateLimitProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.RefreshToken;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.service.AccessTokenService;
import com.whoisthegambleking.backend.service.GuestUpgradeAuthenticationService;
import com.whoisthegambleking.backend.service.RefreshCredentialService;
import com.whoisthegambleking.backend.service.RefreshTokenIssuanceService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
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

import javax.crypto.SecretKey;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = {GamblekingBackendApplication.class, GuestUpgradeAccessIntegrationTest.FixtureConfiguration.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@MockitoBean(types = {StringRedisTemplate.class, com.whoisthegambleking.backend.service.PasswordMailSender.class})
@MockitoSpyBean(types = {GuestUpgradeAuthenticationService.class, RefreshTokenRepository.class, AuthCookies.class, AccessTokenService.class})
class GuestUpgradeAccessIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:upgrade-http-" + UUID.randomUUID();
    private static final String PATH = "/api/auth/upgrade";
    private static final Instant NOW = Instant.parse("2026-12-06T18:00:00.123456Z");
    private static final String EMAIL = "upgrade@example.test";
    private static final String PASSWORD = " Exact mật khẩu nâng cấp ";
    private final MockMvc mvc;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactions;
    private final PasswordEncoder encoder;
    private final GuestUpgradeAuthenticationService upgrade;
    private final RefreshTokenRepository tokens;
    private final RefreshTokenIssuanceService issuance;
    private final AccessTokenService accessTokens;
    private final RefreshCredentialService credentials;
    private final AuthCookies cookies;
    private final JwtDecoder decoder;
    private final StringRedisTemplate redis;
    private final RedisScript<List> script;
    private final RateLimitProperties limits;
    private final AuthProperties auth;
    private final SecretKey key;
    private final JsonMapper json = JsonMapper.builder().build();
    private UUID playerId;
    private UUID currentId;
    private UUID alreadyRevokedId;
    private UUID foreignFamilyId;
    private String guestJwt;
    private String accountJwt;

    @Autowired @org.springframework.beans.factory.annotation.Qualifier("pendingSignupScript")
    private RedisScript<List> pendingScript;
    @Autowired private com.whoisthegambleking.backend.service.ResetMailCipher signupCipher;
    private com.whoisthegambleking.backend.support.SignupRedisFixture signupRedis;

    @Autowired
    GuestUpgradeAccessIntegrationTest(MockMvc mvc, JdbcTemplate jdbc, EntityManager entityManager,
                                      PlatformTransactionManager transactions, PasswordEncoder encoder,
                                      GuestUpgradeAuthenticationService upgrade, RefreshTokenRepository tokens,
                                      RefreshTokenIssuanceService issuance, AccessTokenService accessTokens,
                                      RefreshCredentialService credentials, AuthCookies cookies, JwtDecoder decoder,
                                      StringRedisTemplate redis, RedisScript<List> script,
                                      RateLimitProperties limits, AuthProperties auth, SecretKey key) {
        this.mvc = mvc;
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.transactions = transactions;
        this.encoder = encoder;
        this.upgrade = upgrade;
        this.tokens = tokens;
        this.issuance = issuance;
        this.accessTokens = accessTokens;
        this.credentials = credentials;
        this.cookies = cookies;
        this.decoder = decoder;
        this.redis = redis;
        this.script = script;
        this.limits = limits;
        this.auth = auth;
        this.key = key;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean @Primary
        Clock upgradeClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }

        @Bean @Primary
        SecureRandom upgradeRandom() {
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
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET LOCK_TIMEOUT 5000");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "6");
    }

    @BeforeEach
    void seedDisposableDatabase() {
        signupRedis = new com.whoisthegambleking.backend.support.SignupRedisFixture(redis, pendingScript);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL())).isEqualTo(DATABASE_URL);
        for (String table : List.of("refresh_tokens", "auth_sessions", "players", "accounts")) jdbc.update("DELETE FROM " + table);
        transaction().executeWithoutResult(status -> {
            var guest = new Player("Preserved guest", AvatarCode.AVATAR_02, NOW.minusSeconds(120));
            entityManager.persist(guest);
            var foreign = new Player("Foreign guest", AvatarCode.AVATAR_03, NOW.minusSeconds(120));
            entityManager.persist(foreign);
            var account = new Account("existing@example.test", "preserved-fixture", AccountRole.PLAYER, NOW.minusSeconds(120));
            entityManager.persist(account);
            var linked = new Player("Existing account", AvatarCode.AVATAR_01, NOW.minusSeconds(120));
            linked.linkAccount(account, NOW.minusSeconds(120));
            entityManager.persist(linked);
            var current = new AuthSession(guest, PrincipalType.GUEST, NOW.minusSeconds(90), NOW.plusSeconds(3600));
            var other = new AuthSession(guest, PrincipalType.GUEST, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            var revoked = new AuthSession(guest, PrincipalType.GUEST, NOW.minusSeconds(30), NOW.plusSeconds(3600));
            revoked.revoke(NOW.minusSeconds(10));
            var expired = new AuthSession(guest, PrincipalType.GUEST, NOW.minusSeconds(100), NOW.minusSeconds(1));
            var foreignFamily = new AuthSession(foreign, PrincipalType.GUEST, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            var accountFamily = new AuthSession(linked, PrincipalType.ACCOUNT, NOW.minusSeconds(60), NOW.plusSeconds(3600));
            for (var family : List.of(current, other, revoked, expired, foreignFamily, accountFamily)) entityManager.persist(family);
            entityManager.flush();
            playerId = guest.getId();
            currentId = current.getId();
            alreadyRevokedId = revoked.getId();
            foreignFamilyId = foreignFamily.getId();
            issuance.issueInitial(playerId, currentId);
            issuance.issueInitial(playerId, other.getId());
            guestJwt = accessTokens.issue(guest, current).value();
            issuance.issueInitial(linked.getId(), accountFamily.getId());
            accountJwt = accessTokens.issue(linked, accountFamily).value();
        });
        when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenReturn(List.of(1L, 4L, 600000L));
    }

    @Test
    void upgradePreservesPlayerProfileRetiresEveryOwnedGuestAndCommitsBeforeAuthCookies() throws Exception {
        var request = verificationRequest(guestJwt);
        var before = snapshot();
        var oldProfile = jdbc.queryForMap("SELECT * FROM players WHERE id = ?", playerId);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertUpgradedState();
            return invocation.callRealMethod();
        }).when(cookies).writeRefresh(any(), anyString(), any());
        var result = mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.error").doesNotExist()).andReturn();
        var data = body(result).get("data");
        assertThat(data.properties().stream().map(Map.Entry::getKey)).containsExactlyInAnyOrder(
                "player", "authSessionId", "sessionExpiresAt", "accessToken", "accessTokenExpiresAt");
        var jwt = decoder.decode(data.get("accessToken").asString());
        assertThat(jwt.getSubject()).isEqualTo(playerId.toString());
        assertThat(jwt.getClaimAsString("principalType")).isEqualTo("ACCOUNT");
        assertThat(jwt.getClaimAsString("authSessionId")).isEqualTo(data.get("authSessionId").asString());
        var stored = jdbc.queryForMap("SELECT * FROM players WHERE id = ?", playerId);
        for (String field : List.of("ID", "NICKNAME", "AVATAR_CODE", "CREATED_AT")) assertThat(stored.get(field)).isEqualTo(oldProfile.get(field));
        var account = jdbc.queryForMap("SELECT * FROM accounts WHERE email = ?", EMAIL);
        assertThat(stored.get("ACCOUNT_ID")).isEqualTo(account.get("ID"));
        assertThat(encoder.matches(PASSWORD, (String) account.get("PASSWORD_HASH"))).isTrue();
        assertThat(jwt.getClaimAsString("accountId")).isEqualTo(account.get("ID").toString());
        var cookie = result.getResponse().getCookie(cookies.refreshName());
        assertThat(cookie.getMaxAge()).isEqualTo((int) auth.familyLifetime().toSeconds());
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(result.getResponse().getCookie(cookies.csrfName()).getMaxAge()).isZero();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(3);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(PASSWORD, EMAIL, cookie.getValue(), "passwordHash");
        assertThat(jdbc.queryForObject("SELECT credential_hash FROM refresh_tokens WHERE family_id = ?", String.class,
                UUID.fromString(data.get("authSessionId").asString()))).isEqualTo(credentials.hash(cookie.getValue()));
        var after = snapshot();
        assertThat(after.get("refresh_tokens")).hasSize(4).containsAll(before.get("refresh_tokens"));
        assertThat(after.get("accounts")).hasSize(2).containsAll(before.get("accounts"));
        assertThat(after.get("players")).hasSize(before.get("players").size());
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM auth_sessions WHERE id = ?", OffsetDateTime.class, foreignFamilyId)).isNull();
        for (String table : before.keySet()) if (!List.of("accounts", "players", "auth_sessions", "refresh_tokens").contains(table)) {
            assertThat(after.get(table)).isEqualTo(before.get(table));
        }
        assertOneRegisterAdmission();
        assertNoSessionNoStore(result);
    }

    @ParameterizedTest
    @ValueSource(strings = {"anonymous", "account", "foreign-family"})
    void signedAuthorityAndPersistedOwnershipAreBothRequired(String kind) throws Exception {
        String token = switch (kind) {
            case "anonymous" -> null;
            case "account" -> accountJwt;
            case "foreign-family" -> foreignBoundJwt();
            default -> throw new IllegalArgumentException(kind);
        };
        var request = authorizedRequest(token).content(validBody());
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().is(kind.equals("account") ? 403 : 401))
                .andExpect(jsonPath("$.error.errorCode").value(kind.equals("account") ? "FORBIDDEN" : "UNAUTHENTICATED")).andReturn();
        assertFailurePreserves(result, before);
        assertOneRegisterAdmission();
    }

    @Test
    void duplicateEmailDoesNotLinkPlayerOrRetireItsGuestFamilies() throws Exception {
        var request = authorizedRequest(guestJwt).content(json.writeValueAsString(Map.of("email", "existing@example.test", "password", PASSWORD)));
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.errorCode").value("REGISTRATION_CONFLICT")).andReturn();
        assertFailurePreserves(result, before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing-password", "player-id"})
    void upgradeInputCannotOmitCredentialsOrSelectAnotherPlayer(String input) throws Exception {
        String payload = input.equals("missing-password") ? json.writeValueAsString(Map.of("email", EMAIL))
                : json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD, "playerId", "019b0000-0000-7000-8000-000000000099"));
        var request = authorizedRequest(guestJwt).content(payload);
        var before = snapshot();
        var result = mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode")
                .value(input.equals("missing-password") ? "VALIDATION_ERROR" : "INVALID_REQUEST")).andReturn();
        verify(upgrade, never()).upgrade(any(), any(), any());
        assertFailurePreserves(result, before);
    }

    @Test
    void bearerCannotBypassCsrfAndAdmissionPrecedesCsrfAndBinding() throws Exception {
        var bootstrap = mvc.perform(get("/api/auth/csrf")).andReturn();
        var before = snapshot();
        var result = mvc.perform(remotePost().header(HttpHeaders.AUTHORIZATION, "Bearer " + guestJwt)
                        .cookie(bootstrap.getResponse().getCookie(cookies.csrfName())).content("invalid-json"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN")).andReturn();
        verify(upgrade, never()).upgrade(any(), any(), any());
        assertFailurePreserves(result, before);
        assertOneRegisterAdmission();
    }

    @ParameterizedTest
    @ValueSource(strings = {"limit", "unavailable"})
    void sharedRegisterQuotaRejectsBeforeAuthenticationCsrfAndWrites(String failure) throws Exception {
        if (failure.equals("limit")) when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenReturn(List.of(0L, 0L, 1200L));
        else when(redis.execute(eq(script), anyList(), anyString(), anyString())).thenThrow(new QueryTimeoutException("private-redis-fixture"));
        var before = snapshot();
        var result = mvc.perform(remotePost().content("invalid-json")).andExpect(status().is(failure.equals("limit") ? 429 : 503))
                .andExpect(jsonPath("$.error.errorCode").value(failure.equals("limit") ? "RATE_LIMITED" : "RATE_LIMIT_UNAVAILABLE")).andReturn();
        if (failure.equals("limit")) assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("private-redis-fixture");
        verify(upgrade, never()).upgrade(any(), any(), any());
        assertFailurePreserves(result, before);
        assertOneRegisterAdmission();
    }

    @Test
    void signingFailureRollsBackAccountLinkAllGuestRetirementsAndNewCredentials() throws Exception {
        var request = verificationRequest(guestJwt);
        var before = snapshot();
        doAnswer(invocation -> { assertUpgradedState(); throw new AppException(ErrorCode.INTERNAL_ERROR); })
                .when(accessTokens).issue(any(), any());
        var result = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.errorCode").value("INTERNAL_ERROR")).andReturn();
        assertFailurePreserves(result, before);
    }

    @Test
    void lateCommitFailureRestoresGuestIdentityFamiliesAndOldRefreshHashesWithoutCookies() throws Exception {
        var request = verificationRequest(guestJwt);
        var before = snapshot();
        doAnswer(invocation -> {
            var saved = (RefreshToken) invocation.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) { ReflectionTestUtils.setField(saved.getFamily(), "revokedAt", NOW.minusSeconds(1)); }
            });
            return saved;
        }).when(tokens).saveAndFlush(any());
        var result = mvc.perform(request).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.errorCode").value("INTERNAL_ERROR")).andReturn();
        assertFailurePreserves(result, before);
    }

    @Test
    void waitingUpgradeRechecksFamilyRevocationCommittedWhilePlayerLockWasHeld() throws Exception {
        var request = verificationRequest(guestJwt);
        var before = snapshot();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var holder = executor.submit(() -> transaction().executeWithoutResult(status -> {
                entityManager.find(Player.class, playerId, LockModeType.PESSIMISTIC_WRITE);
                locked.countDown();
                awaitLatch(release);
                jdbc.update("UPDATE auth_sessions SET revoked_at = ?, revision = revision + 1 WHERE id = ?", NOW, currentId);
            }));
            awaitLatch(locked);
            var contender = executor.submit(() -> mvc.perform(request).andReturn());
            await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            assertThat(contender.isDone()).isFalse();
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            var result = contender.get(10, TimeUnit.SECONDS);
            assertThat(result.getResponse().getStatus()).isEqualTo(401);
            assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo("UNAUTHENTICATED");
            assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
            var after = snapshot();
            for (String table : before.keySet()) {
                if (!table.equals("auth_sessions")) assertThat(after.get(table)).isEqualTo(before.get(table));
                else assertThat(after.get(table).stream().filter(row -> !row.get("ID").equals(currentId)).toList())
                        .isEqualTo(before.get(table).stream().filter(row -> !row.get("ID").equals(currentId)).toList());
            }
            assertNoSessionNoStore(result);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void assertUpgradedState() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM players", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT account_id FROM players WHERE id = ?", UUID.class, playerId)).isNotNull();
        var guests = jdbc.queryForList("SELECT id, revoked_at FROM auth_sessions WHERE player_id = ? AND principal_type = 'GUEST'", playerId);
        assertThat(guests).hasSize(4);
        for (var row : guests) assertThat(((OffsetDateTime) row.get("REVOKED_AT")).toInstant())
                .isEqualTo(row.get("ID").equals(alreadyRevokedId) ? NOW.minusSeconds(10) : NOW);
    }

    private String foreignBoundJwt() throws Exception {
        var claims = new JWTClaimsSet.Builder(SignedJWT.parse(guestJwt).getJWTClaimsSet()).claim("authSessionId", foreignFamilyId.toString()).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }

    private MockHttpServletRequestBuilder authorizedRequest(String jwt) throws Exception {
        var bootstrap = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        var request = remotePost().cookie(bootstrap.getResponse().getCookie(cookies.csrfName()))
                .header("X-CSRF-TOKEN", body(bootstrap).get("data").get("token").asString());
        if (jwt != null) request.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt);
        return request;
    }

    private MockHttpServletRequestBuilder verificationRequest(String jwt) throws Exception {
        var started = mvc.perform(authorizedRequest(jwt).content(validBody())).andExpect(status().isAccepted()).andReturn();
        var cookie = started.getResponse().getCookie(cookies.signupName());
        var otp = signupRedis.otp(cookie.getValue(), credentials, signupCipher);
        var bootstrap = mvc.perform(get("/api/auth/csrf")).andReturn();
        org.mockito.Mockito.clearInvocations(redis, upgrade);
        return post(PATH + "/verify").contentType(MediaType.APPLICATION_JSON)
                .with(request -> { request.setRemoteAddr("192.0.2.9"); return request; })
                .cookie(cookie, bootstrap.getResponse().getCookie(cookies.csrfName()))
                .header("X-CSRF-TOKEN", body(bootstrap).get("data").get("token").asString()).header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .content(json.writeValueAsString(Map.of("otp", otp)));
    }

    private String validBody() { return json.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD)); }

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

    private void assertOneRegisterAdmission() throws Exception {
        var keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(eq(script), keys.capture(), eq(Integer.toString(limits.register().limit())), eq(Long.toString(limits.register().window().toMillis())));
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(new byte[]{(byte) 192, 0, 2, 9}));
        assertThat(keys.getValue()).containsExactly(limits.namespace() + ":register:" + digest);
    }

    private TransactionTemplate transaction() {
        var transaction = new TransactionTemplate(transactions);
        transaction.setTimeout(15);
        return transaction;
    }

    private void awaitLatch(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException("Interrupted test synchronization", error); }
    }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("accounts", "players", "auth_sessions", "refresh_tokens", "categories", "subcategories", "questions", "question_versions", "admin_audit_logs")) {
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        result.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return result;
    }
}
