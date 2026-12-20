package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.configuration.AuthCookies;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GuestUpgradeRequest;
import com.whoisthegambleking.backend.service.SignupCompletionService;
import com.whoisthegambleking.backend.service.SignupOtpService;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.service.AccessTokenService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:group1-http;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Import(AuthenticationHttpSupport.FixtureConfiguration.class)
@MockitoBean(types = {StringRedisTemplate.class, com.whoisthegambleking.backend.service.PasswordMailSender.class})
@MockitoSpyBean(types = AccessTokenService.class)
public abstract class AuthenticationHttpSupport {
    protected static final Instant NOW = Instant.parse("2026-12-07T04:00:00Z");
    protected static final String PASSWORD = " Good password fixture 123 ";
    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected AuthCookies cookies;
    @Autowired protected JwtDecoder decoder;
    @Autowired protected StringRedisTemplate redis;
    @Autowired protected AccessTokenService accessTokens;
    @Autowired protected EntityManager entities;
    @Autowired protected PlatformTransactionManager transactions;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("pendingSignupScript")
    protected org.springframework.data.redis.core.script.RedisScript<List> pendingScript;
    @Autowired protected com.whoisthegambleking.backend.service.ResetMailCipher signupCipher;
    @Autowired protected com.whoisthegambleking.backend.service.RefreshCredentialService signupSecrets;
    @Autowired private PasswordEncoder fixturePasswordEncoder;
    @Autowired private Clock fixtureClock;
    @Autowired private SignupOtpService fixtureSignup;
    protected SignupRedisFixture signupRedis;
    protected final JsonMapper json = JsonMapper.builder().build();

    @TestConfiguration(proxyBeanMethods = false)
    public static class FixtureConfiguration {
        @Bean @Primary Clock groupClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    protected String expectedDatabaseUrl() { return "jdbc:h2:mem:group1-http"; }

    @BeforeEach
    void isolatedSeedAndOfflineQuota() {
        assertThat(expectedDatabaseUrl()).startsWith("jdbc:h2:mem:");
        assertThat(jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getURL()))
                .isEqualTo(expectedDatabaseUrl());
        // Discover only optional tables from this disposable test schema as later migrations arrive.
        var tables = jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'", String.class);
        if (tables.contains("GAME_RULE_ACTIVATIONS")) {
            jdbc.update("UPDATE game_rule_activations SET rule_set_id=NULL, activated_at=NULL, revision=0");
        }
        if (tables.contains("GAME_SESSIONS")) {
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,
                        score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE phase<>'CREATED'
                    """);
        }
        for (String table : List.of("question_reports", "game_presentation_commands", "game_expert_panel_uses", "game_phone_friend_uses", "game_audience_uses", "game_fifty_fifty_uses", "game_answers", "game_session_questions", "game_sessions", "game_rule_levels", "game_rule_tiers", "game_rule_sets", "password_mail_outbox", "password_reset_tokens", "refresh_tokens", "auth_sessions", "players", "accounts", "admin_audit_logs")) {
            if (tables.contains(table.toUpperCase(java.util.Locale.ROOT))) jdbc.update("DELETE FROM " + table);
        }
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(List.of(1L, 1L, 60000L));
        signupRedis = new SignupRedisFixture(redis, pendingScript);
    }

    protected MockHttpServletRequestBuilder authPost(String path, String content) throws Exception {
        var bootstrap = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn();
        return post(path).cookie(bootstrap.getResponse().getCookie(cookies.csrfName()))
                .header("X-CSRF-TOKEN", data(bootstrap).get("token").asString())
                .contentType(MediaType.APPLICATION_JSON).content(content);
    }

    protected <T> java.util.List<T> contend(java.util.UUID playerId, java.util.List<java.util.concurrent.Callable<T>> work) throws Exception {
        var locked = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(work.size() + 1);
        try {
            var holder = executor.submit(() -> new org.springframework.transaction.support.TransactionTemplate(transactions)
                    .executeWithoutResult(tx -> {
                        entities.find(com.whoisthegambleking.backend.entity.Player.class, playerId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
                        locked.countDown();
                        try { if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("release timeout"); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
                    }));
            assertThat(locked.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var contenders = work.stream().map(executor::submit).toList();
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(2)).pollInterval(java.time.Duration.ofMillis(10))
                    .untilAsserted(() -> assertThat(jdbc.queryForObject(
                            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(work.size()));
            release.countDown(); holder.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var results = new java.util.ArrayList<T>();
            for (var contender : contenders) results.add(contender.get(5, java.util.concurrent.TimeUnit.SECONDS));
            return results;
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
    }

    protected MvcResult guest() throws Exception {
        return mvc.perform(authPost("/api/auth/guest", "{\"nickname\":\" Guest player \"}"))
                .andExpect(status().isCreated()).andReturn();
    }

    protected MvcResult register() throws Exception {
        // Unrelated endpoint tests need a persisted account fixture, not repeated OTP flows.
        String passwordHash = fixturePasswordEncoder.encode(PASSWORD);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var now = fixtureClock.instant();
            var account = new Account("member@example.test", passwordHash, AccountRole.PLAYER, now);
            var player = new Player("Member", AvatarCode.AVATAR_01, now);
            entities.persist(account);
            player.linkAccount(account, now);
            entities.persist(player);
        });
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of(
                "email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
    }

    protected SignupCompletionService.RegisteredAccount upgrade(PlayerPrincipal principal, String email, String password) {
        var start = fixtureSignup.upgrade(null, principal, new GuestUpgradeRequest(email, password));
        var cookie = start.session().cookie();
        var otp = signupRedis.otp(cookie, signupSecrets, signupCipher);
        return fixtureSignup.verify(cookie, otp, principal);
    }

    protected org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder upgradeVerification(MvcResult guest, String content) throws Exception {
        var started = mvc.perform(authPost("/api/auth/upgrade", content).header(org.springframework.http.HttpHeaders.AUTHORIZATION, bearer(guest)))
                .andExpect(status().isAccepted()).andReturn();
        var cookie = started.getResponse().getCookie(cookies.signupName());
        return authPost("/api/auth/upgrade/verify", json.writeValueAsString(Map.of("otp", signupRedis.otp(cookie.getValue(), signupSecrets, signupCipher))))
                .cookie(cookie).header(org.springframework.http.HttpHeaders.AUTHORIZATION, bearer(guest));
    }

    protected String bearer(MvcResult authentication) { return "Bearer " + data(authentication).get("accessToken").asString(); }
    protected JsonNode body(MvcResult result) { return json.readTree(result.getResponse().getContentAsByteArray()); }
    protected JsonNode data(MvcResult result) { return body(result).get("data"); }
    protected Map<String, List<Map<String, Object>>> snapshot() {
        var result = new LinkedHashMap<String, List<Map<String, Object>>>();
        var tables = jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME <> 'flyway_schema_history' ORDER BY TABLE_NAME", String.class);
        for (String table : tables) {
            String key = table.equals("GAME_RULE_ACTIVATIONS") ? "mode" : "id";
            result.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY " + key));
        }
        return result;
    }
}
