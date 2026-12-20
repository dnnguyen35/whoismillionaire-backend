package com.whoisthegambleking.backend.controller;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed JWT -> controller -> transactional service -> real H2 -> generated safe DTO. */
class GameSessionCreationAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String PATH = "/api/game-sessions";
    private static final UUID REQUEST = new UUID(0, 1);
    @Autowired private GameRuleVersionService versions;
    private final List<UUID> playerIds = new ArrayList<>();
    private final List<Long> questionIds = new ArrayList<>();
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
    private UUID ruleId;
    private long category;
    private long subcategory;

    private record Actor(UUID playerId, UUID accountId, UUID familyId, String authorization) {}

    private Actor actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            boolean guest = role.equals("GUEST");
            var player = new Player("HTTP " + role, AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (!guest) {
                account = new Account(role.toLowerCase(java.util.Locale.ROOT) + "@example.test", "fixture-hash", AccountRole.valueOf(role), NOW);
                entities.persist(account); player.linkAccount(account, NOW);
            }
            entities.persist(player); playerIds.add(player.getId());
            var family = new AuthSession(player, guest ? PrincipalType.GUEST : PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), account == null ? null : account.getId(), family.getId(),
                    "Bearer " + accessTokens.issue(player, family).value());
        });
    }

    private UUID activate(boolean defaultTimer, int count) {
        UUID id = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(count - 1, 45), new GameRuleRequest.Tier(0, 60)),
                IntStream.rangeClosed(1, count).mapToObj(number -> new GameRuleRequest.Level(number * 100L, false)).toList(),
                10, 86400, true, true, defaultTimer));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", id, timestamp);
        return id;
    }

    @BeforeEach void committedCatalogAndRule() {
        ruleId = activate(true, 2);
        jdbc.update("INSERT INTO categories(code) VALUES ('F22_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F22_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F22_HTTP_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN','Fixture question','A','B','C','D','A','Fixture explanation',?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : 4, category, subcategory,
                    "http_" + tier, "a".repeat(64), timestamp);
        }
    }

    @AfterEach void removeOnlyOwnedGameAndCatalogFixtures() {
        for (UUID player : playerIds) {
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_sessions WHERE player_id=?", player);
        }
        for (long question : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private MockHttpServletRequestBuilder create(Actor actor, String content) {
        return post(PATH).header(HttpHeaders.AUTHORIZATION, actor.authorization()).contentType(MediaType.APPLICATION_JSON).content(content);
    }
    private String request(UUID id, Boolean timing) {
        return "{\"requestId\":\"" + id + "\",\"timerEnabled\":" + timing + "}";
    }
    private void receipt(MvcResult result, UUID rules, boolean timing, int count) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID")).isNotBlank();
        assertThat(data(result).propertyNames()).containsExactlyInAnyOrder("sessionId", "mode", "ruleSetId", "timerEnabled", "questionCount", "createdAt");
        assertThat(UUID.fromString(data(result).get("sessionId").asString()).version()).isEqualTo(7);
        assertThat(data(result).get("mode").asString()).isEqualTo("CHALLENGE");
        assertThat(data(result).get("ruleSetId").asString()).isEqualTo(rules.toString());
        assertThat(data(result).get("timerEnabled").asBoolean()).isEqualTo(timing);
        assertThat(data(result).get("questionCount").asInt()).isEqualTo(count);
        assertThat(data(result).get("createdAt").asString()).isEqualTo(NOW.toString());
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void signedSupportedPrincipalCreatesOnlyItsOwnRunWithExactSafeReceipt(String role) throws Exception {
        var actor = actor(role);
        boolean timed = !role.equals("PLAYER");
        String content = role.equals("GUEST") ? "{\"requestId\":\"" + REQUEST + "\"}" : request(REQUEST, timed);
        var before = snapshot();
        var created = mvc.perform(create(actor, content)).andExpect(status().isCreated()).andReturn();
        receipt(created, ruleId, timed, 2);
        UUID id = UUID.fromString(data(created).get("sessionId").asString());
        assertThat(jdbc.queryForObject("SELECT player_id FROM game_sessions WHERE id=?", UUID.class, id)).isEqualTo(actor.playerId());
        assertThat(jdbc.queryForObject("SELECT timer_enabled FROM game_sessions WHERE id=?", Boolean.class, id)).isEqualTo(timed);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions WHERE session_id=?", Integer.class, id)).isEqualTo(2);
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_SESSIONS", "GAME_SESSION_QUESTIONS").contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        if (role.equals("GUEST")) {
            // Explicit JSON null normalizes like the omitted field and must preserve the receipt.
            var replay = mvc.perform(create(actor, request(REQUEST, null))).andExpect(status().isCreated()).andReturn();
            assertThat(data(replay)).isEqualTo(data(created));
            assertThat(snapshot()).isEqualTo(after);
        }
    }

    @Test void releasedReceiptMapsOriginalLazyRuleAfterNewActivationAndAnotherActiveRun() throws Exception {
        var actor = actor("GUEST"); UUID originalRule = activate(false, 2);
        var first = mvc.perform(create(actor, request(REQUEST, null))).andExpect(status().isCreated()).andReturn();
        receipt(first, originalRule, false, 2);
        UUID firstId = UUID.fromString(data(first).get("sessionId").asString());
        jdbc.update("UPDATE game_sessions SET active_player_id=NULL,revision=revision+1 WHERE id=?", firstId);
        UUID nextRule = activate(true, 1);
        jdbc.update("UPDATE questions SET status='DISABLED',revision=revision+1 WHERE id=?", questionIds.get(1));
        var next = mvc.perform(create(actor, request(new UUID(0, 2), null))).andExpect(status().isCreated()).andReturn();
        receipt(next, nextRule, true, 1);
        var before = snapshot();
        // Explicit timing leaves the old rule lazy in the business helper: mapper must run inside its transaction.
        var replay = mvc.perform(create(actor, request(REQUEST, false))).andExpect(status().isCreated()).andReturn();
        assertThat(data(replay)).isEqualTo(data(first));
        var defaultReplay = mvc.perform(create(actor, request(REQUEST, null))).andExpect(status().isCreated()).andReturn();
        assertThat(data(defaultReplay)).isEqualTo(data(first));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"payload-change", "new-request"})
    void conflictingPayloadOrSecondActiveRequestReturns409WithoutWrites(String scenario) throws Exception {
        var actor = actor("PLAYER");
        mvc.perform(create(actor, request(REQUEST, true))).andExpect(status().isCreated());
        var before = snapshot();
        UUID requestId = scenario.equals("payload-change") ? REQUEST : new UUID(0, 2);
        mvc.perform(create(actor, request(requestId, false))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.error.errorCode").value(scenario.equals("payload-change") ? "REQUEST_ID_CONFLICT" : "ACTIVE_GAME_SESSION_EXISTS"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void sameClientRequestIdForTwoPrincipalsCreatesTwoOwnedReceipts() throws Exception {
        var guest = actor("GUEST"); var member = actor("PLAYER");
        var first = mvc.perform(create(guest, request(REQUEST, true))).andExpect(status().isCreated()).andReturn();
        var second = mvc.perform(create(member, request(REQUEST, false))).andExpect(status().isCreated()).andReturn();
        assertThat(data(first).get("sessionId")).isNotEqualTo(data(second).get("sessionId"));
        assertThat(jdbc.queryForList("SELECT player_id FROM game_sessions", UUID.class)).containsExactlyInAnyOrder(guest.playerId(), member.playerId());
        var before = snapshot();
        var replay = mvc.perform(create(member, request(REQUEST, false))).andExpect(status().isCreated()).andReturn();
        assertThat(data(replay)).isEqualTo(data(second));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"unknown-owner", "duplicate", "trailing", "string-boolean", "empty-boolean", "numeric-boolean", "missing-id", "malformed-id"})
    void strictRequestRejectsOwnershipSpoofingAmbiguousPayloadAndCoercions(String scenario) throws Exception {
        var actor = actor("PLAYER");
        String start = "{\"requestId\":\"" + REQUEST + "\"";
        String content = switch (scenario) {
            case "unknown-owner" -> start + ",\"playerId\":\"" + actor.playerId() + "\"}";
            case "duplicate" -> start + ",\"requestId\":\"" + new UUID(0, 2) + "\"}";
            case "trailing" -> start + "} {}";
            case "string-boolean" -> start + ",\"timerEnabled\":\"false\"}";
            case "empty-boolean" -> start + ",\"timerEnabled\":\"\"}";
            case "numeric-boolean" -> start + ",\"timerEnabled\":1}";
            case "missing-id" -> "{\"timerEnabled\":true}";
            case "malformed-id" -> "{\"requestId\":\"not-a-uuid\"}";
            default -> throw new AssertionError(scenario);
        };
        var before = snapshot();
        var result = mvc.perform(create(actor, content)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.error.errorCode").value(scenario.equals("missing-id") ? "VALIDATION_ERROR" : "INVALID_REQUEST")).andReturn();
        if (scenario.equals("missing-id")) assertThat(body(result).get("error").get("details").get(0).get("field").asString()).isEqualTo("requestId");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"anonymous", "cookie-only", "invalid-bearer"})
    void requiresValidBearerAndDoesNotAuthenticateFromCookies(String scenario) throws Exception {
        var request = post(PATH).contentType(MediaType.APPLICATION_JSON).content(request(REQUEST, true));
        if (scenario.equals("cookie-only")) request.cookie(new Cookie(cookies.refreshName(), "fixture-cookie"));
        if (scenario.equals("invalid-bearer")) request.header(HttpHeaders.AUTHORIZATION, "Bearer invalid-fixture");
        var before = snapshot();
        mvc.perform(request).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.error.errorCode").value(scenario.equals("invalid-bearer") ? "INVALID_TOKEN" : "UNAUTHENTICATED"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked-account"})
    void signedOldBearerCannotReplayAfterPersistedRevocationOrLock(String scenario) throws Exception {
        var actor = actor("PLAYER");
        mvc.perform(create(actor, request(REQUEST, true))).andExpect(status().isCreated());
        if (scenario.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
        var before = snapshot();
        mvc.perform(create(actor, request(REQUEST, true))).andExpect(status().is(scenario.equals("revoked") ? 401 : 403))
                .andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.error.errorCode").value(scenario.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void unconfiguredRuleReturns503WithoutCreatingGameOrSeed() throws Exception {
        var actor = actor("GUEST");
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=NULL,activated_at=NULL,revision=0 WHERE mode='CHALLENGE'");
        var before = snapshot();
        mvc.perform(create(actor, request(REQUEST, null))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.errorCode").value("GAME_RULE_UNAVAILABLE"));
        assertThat(snapshot()).isEqualTo(before);
    }
}
