package com.whoisthegambleking.backend.controller;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.whoisthegambleking.backend.configuration.SecurityProperties;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.service.AccessTokenService;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
class PlayerProfileAccessIntegrationTest {
    private static final String DATABASE_URL = "jdbc:h2:mem:profile-http-" + UUID.randomUUID();
    private static final String PATH = "/api/players/me";
    private static final Instant NOW = Instant.parse("2026-12-07T02:00:00Z");
    private static final Instant CREATED = NOW.minusSeconds(60);
    private static final String UPDATE = "{\"nickname\":\"  Người\\u00a0 chơi mới  \",\"avatarCode\":\"AVATAR_12\"}";
    private final MockMvc mvc;
    private final JdbcTemplate jdbc;
    private final EntityManager entities;
    private final PlatformTransactionManager transactions;
    private final AccessTokenService accessTokens;
    private final SecretKey key;
    private final SecurityProperties security;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, UUID> playerIds = new LinkedHashMap<>();
    private final Map<String, UUID> accountIds = new LinkedHashMap<>();
    private final Map<String, UUID> familyIds = new LinkedHashMap<>();
    private final Map<String, String> bearers = new LinkedHashMap<>();

    @Autowired
    PlayerProfileAccessIntegrationTest(MockMvc mvc, JdbcTemplate jdbc, EntityManager entities,
                                      PlatformTransactionManager transactions, AccessTokenService accessTokens,
                                      SecretKey key, SecurityProperties security) {
        this.mvc = mvc;
        this.jdbc = jdbc;
        this.entities = entities;
        this.transactions = transactions;
        this.accessTokens = accessTokens;
        this.key = key;
        this.security = security;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration {
        @Bean @Primary
        Clock profileClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DATABASE_URL);
        registry.add("spring.datasource.username", () -> "sa");
        registry.add("spring.datasource.password", () -> "");
    }

    @BeforeEach
    void seedOnlyDisposableDatabase() {
        assertThat(jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getURL()))
                .isEqualTo(DATABASE_URL);
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM auth_sessions");
        jdbc.update("DELETE FROM players");
        jdbc.update("DELETE FROM accounts");
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            for (String role : List.of("GUEST", "PLAYER", "ADMIN")) {
                var player = new Player("Original " + role, AvatarCode.AVATAR_01, CREATED);
                boolean guest = role.equals("GUEST");
                if (!guest) {
                    var account = new Account(role.toLowerCase(java.util.Locale.ROOT) + "@example.test",
                            "profile-secret-fixture", AccountRole.valueOf(role), CREATED);
                    entities.persist(account);
                    player.linkAccount(account, CREATED);
                    accountIds.put(role, account.getId());
                }
                entities.persist(player);
                var family = new AuthSession(player, guest ? PrincipalType.GUEST : PrincipalType.ACCOUNT,
                        CREATED, NOW.plusSeconds(3600));
                entities.persist(family);
                entities.flush();
                playerIds.put(role, player.getId());
                familyIds.put(role, family.getId());
                bearers.put(role, "Bearer " + accessTokens.issue(player, family).value());
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void eachSupportedPrincipalReadsEditsReloadsOnlyItsProfileAndListsAvatars(String role) throws Exception {
        var before = snapshot();
        var read = mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get(role)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.nickname").value("Original " + role)).andReturn();
        assertProfile(read, playerIds.get(role), "Original " + role, "AVATAR_01", CREATED);
        var avatars = mvc.perform(get(PATH + "/avatar-options").header(HttpHeaders.AUTHORIZATION, bearers.get(role)))
                .andExpect(status().isOk()).andReturn();
        assertThat(json.readValue(body(avatars).get("data").toString(), List.class)).containsExactly(
                "AVATAR_01", "AVATAR_02", "AVATAR_03", "AVATAR_04", "AVATAR_05", "AVATAR_06",
                "AVATAR_07", "AVATAR_08", "AVATAR_09", "AVATAR_10", "AVATAR_11", "AVATAR_12");
        assertStateless(avatars);
        assertThat(snapshot()).isEqualTo(before);

        // Bearer-only mutations do not depend on auth cookies or CSRF bootstrap.
        var updated = mvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get(role))
                        .contentType(MediaType.APPLICATION_JSON).content(UPDATE))
                .andExpect(status().isOk()).andReturn();
        assertProfile(updated, playerIds.get(role), "Người chơi mới", "AVATAR_12", NOW);
        var reload = mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get(role)))
                .andExpect(status().isOk()).andReturn();
        assertThat(body(reload).get("data")).isEqualTo(body(updated).get("data"));
        assertThat(jdbc.queryForObject("SELECT revision FROM players WHERE id = ?", Long.class, playerIds.get(role)))
                .isEqualTo(1L);
        var after = snapshot();
        assertThat(after.get("players").stream().filter(row -> !row.get("ID").equals(playerIds.get(role))).toList())
                .isEqualTo(before.get("players").stream().filter(row -> !row.get("ID").equals(playerIds.get(role))).toList());
        after.remove("players");
        before.remove("players");
        assertThat(after).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"read", "update", "avatars"})
    void anonymousRequestsCannotAccessAnyProfileEndpoint(String operation) throws Exception {
        var before = snapshot();
        var request = operation.equals("update") ? patch(PATH).contentType(MediaType.APPLICATION_JSON).content(UPDATE)
                : get(operation.equals("avatars") ? PATH + "/avatar-options" : PATH);
        assertError(mvc.perform(request).andReturn(), ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void refreshCookieCannotAuthorizeProfileMutation() throws Exception {
        var before = snapshot();
        assertError(mvc.perform(patch(PATH).cookie(new Cookie("gk-refresh", "opaque-fixture"))
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE)).andReturn(), ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"nickname\":\"Valid name\",\"avatarCode\":\"AVATAR_02\",\"playerId\":\"foreign\"}",
            "{\"nickname\":\"First\",\"nickname\":\"Second\",\"avatarCode\":\"AVATAR_02\"}",
            "{\"nickname\":\"Valid name\",\"avatarCode\":\"AVATAR_02\"} {}",
            "{\"nickname\":\"Valid name\",\"avatarCode\":1}",
            "{\"nickname\":\"Valid name\",\"avatarCode\":\"1\"}",
            "{\"nickname\":\"Valid name\",\"avatarCode\":\"UNAPPROVED\"}",
            "{\"nickname\":123,\"avatarCode\":\"AVATAR_02\"}"
    })
    void strictProfileBindingRejectsSelectorsAndMalformedValuesWithoutWrites(String input) throws Exception {
        var before = snapshot();
        var result = mvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get("GUEST"))
                .contentType(MediaType.APPLICATION_JSON).content(input)).andReturn();
        assertError(result, ErrorCode.INVALID_REQUEST);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing-avatar", "invalid-nickname"})
    void beanAndServiceValidationReturnSafeFieldDetailsWithoutMutation(String scenario) throws Exception {
        var before = snapshot();
        String input = scenario.equals("missing-avatar") ? "{\"nickname\":\"Valid name\"}"
                : "{\"nickname\":\"A\",\"avatarCode\":\"AVATAR_02\"}";
        var result = mvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get("PLAYER"))
                .contentType(MediaType.APPLICATION_JSON).content(input)).andReturn();
        assertError(result, ErrorCode.VALIDATION_ERROR);
        assertThat(body(result).get("error").get("details").get(0).get("field").asString())
                .isEqualTo(scenario.equals("missing-avatar") ? "avatarCode" : "nickname");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"foreign-account", "account-on-guest", "upgraded-guest"})
    void signedButMismatchedCurrentPlayerClaimsCannotReadEditOrList(String scenario) throws Exception {
        UUID playerId = playerIds.get(scenario.equals("account-on-guest") ? "GUEST" : "PLAYER");
        String type = scenario.equals("upgraded-guest") ? "GUEST" : "ACCOUNT";
        String token = signed(playerId, type, type.equals("GUEST") ? null : accountIds.get("ADMIN"));
        var before = snapshot();
        assertError(mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, token)).andReturn(), ErrorCode.FORBIDDEN);
        assertError(mvc.perform(get(PATH + "/avatar-options").header(HttpHeaders.AUTHORIZATION, token)).andReturn(), ErrorCode.FORBIDDEN);
        assertError(mvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(UPDATE)).andReturn(), ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void missingPlayerReturnsStable404() throws Exception {
        var before = snapshot();
        assertError(mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION,
                signed(UUID.randomUUID(), "GUEST", null))).andReturn(), ErrorCode.PLAYER_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void normalizedNoOpPreservesCommittedTimestampsAndRevision() throws Exception {
        var before = snapshot();
        var result = mvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get("GUEST"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"  Original   GUEST  \",\"avatarCode\":\"AVATAR_01\"}"))
                .andExpect(status().isOk()).andReturn();
        assertProfile(result, playerIds.get("GUEST"), "Original GUEST", "AVATAR_01", CREATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void actualCommitFailureReturnsConflictAndRollsBackTheProfile() throws Exception {
        jdbc.execute("ALTER TABLE players ADD CONSTRAINT ck_profile_test_commit CHECK (avatar_code <> 'AVATAR_12')");
        try {
            var before = snapshot();
            var result = mvc.perform(patch(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get("GUEST"))
                    .contentType(MediaType.APPLICATION_JSON).content(UPDATE)).andReturn();
            assertError(result, ErrorCode.CONCURRENT_MODIFICATION);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE players DROP CONSTRAINT ck_profile_test_commit");
        }
    }

    @Test
    void revokedRefreshFamilyDoesNotInvalidateAnUnexpiredStatelessAccessToken() throws Exception {
        jdbc.update("UPDATE auth_sessions SET revoked_at = ? WHERE id = ?", NOW, familyIds.get("GUEST"));
        var before = snapshot();
        mvc.perform(get(PATH).header(HttpHeaders.AUTHORIZATION, bearers.get("GUEST")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.playerId").value(playerIds.get("GUEST").toString()));
        assertThat(snapshot()).isEqualTo(before);
    }

    private String signed(UUID playerId, String type, UUID accountId) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(security.issuer()).audience(security.audience())
                .subject(playerId.toString()).issueTime(Date.from(NOW.minusSeconds(1)))
                .expirationTime(Date.from(NOW.plusSeconds(600))).claim("principalType", type)
                .claim("authSessionId", familyIds.get("GUEST").toString()).claim("roles", List.of("PLAYER"));
        if (accountId != null) claims.claim("accountId", accountId.toString());
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
        jwt.sign(new MACSigner(key));
        return "Bearer " + jwt.serialize();
    }

    private void assertProfile(MvcResult result, UUID id, String nickname, String avatar, Instant updated) {
        var root = body(result);
        assertThat(root.propertyNames()).isEqualTo(Set.of("data", "error", "traceId"));
        var data = root.get("data");
        assertThat(data.propertyNames()).isEqualTo(Set.of("playerId", "nickname", "avatarCode", "createdAt", "updatedAt"));
        assertThat(data.get("playerId").asString()).isEqualTo(id.toString());
        assertThat(data.get("nickname").asString()).isEqualTo(nickname);
        assertThat(data.get("avatarCode").asString()).isEqualTo(avatar);
        assertThat(Instant.parse(data.get("createdAt").asString())).isEqualTo(CREATED);
        assertThat(Instant.parse(data.get("updatedAt").asString())).isEqualTo(updated);
        assertStateless(result);
    }

    private void assertError(MvcResult result, ErrorCode code) {
        assertThat(result.getResponse().getStatus()).isEqualTo(code.getStatus().value());
        var root = body(result);
        assertThat(root.get("data").isNull()).isTrue();
        assertThat(root.get("error").get("errorCode").asString()).isEqualTo(code.name());
        assertThat(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8))
                .doesNotContain("profile-secret-fixture", "example.test");
        assertStateless(result);
    }

    private void assertStateless(MvcResult result) {
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID"));
    }

    private JsonNode body(MvcResult result) { return json.readTree(result.getResponse().getContentAsByteArray()); }

    private Map<String, List<Map<String, Object>>> snapshot() {
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : List.of("categories", "subcategories", "questions", "question_versions", "admin_audit_logs",
                "accounts", "players", "auth_sessions", "refresh_tokens")) {
            rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"));
        }
        rows.put("flyway", jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\""));
        return rows;
    }
}
