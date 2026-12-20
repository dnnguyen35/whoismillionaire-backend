package com.whoisthegambleking.backend.controller;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real signed-JWT HTTP -> service -> H2 boundary; aggregate and lock-wait matrices stay F40.3/.4. */
class AdminStatisticsAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String PATH = "/api/admin/statistics";
    private static final Instant BASE = NOW.minusSeconds(60);
    @Autowired private GameSessionRepository games;
    private Actor admin;
    private UUID rule;
    private UUID historicalRule;
    private long category;
    private long subcategory;
    private long question;
    private UUID version;

    private record Actor(UUID playerId, UUID accountId, UUID familyId, String authorization) {}

    private Actor actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Statistics " + role, AvatarCode.AVATAR_01, BASE);
            Account account = null;
            boolean guest = role.equals("GUEST");
            if (!guest) {
                account = new Account(player.getId() + "@statistics-http.test", "private-fixture-hash", AccountRole.valueOf(role), BASE);
                entities.persist(account); player.linkAccount(account, BASE);
            }
            entities.persist(player);
            var family = new AuthSession(player, guest ? PrincipalType.GUEST : PrincipalType.ACCOUNT, BASE, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), account == null ? null : account.getId(), family.getId(),
                    "Bearer " + accessTokens.issue(player, family).value());
        });
    }

    private UUID rule(UUID legacyId) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var saved = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, true), BASE);
            if (legacyId != null) ReflectionTestUtils.setField(saved, "id", legacyId);
            entities.persist(saved); return saved.getId();
        });
    }

    @BeforeEach void fixtures() {
        admin = actor("ADMIN"); rule = rule(null);
        historicalRule = rule(UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155"));
        // No activation: statistics includes all persisted versions by default.
    }

    private void catalog() {
        var at = BASE.atOffset(ZoneOffset.UTC);
        jdbc.update("INSERT INTO categories(code) VALUES ('F40_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F40_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F40_5_PRIVATE','ACTIVE',1,?,?)", at, at);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F40_5_PRIVATE'", Long.class);
        version = UuidCreator.getTimeOrderedEpoch(BASE);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private statistics question','A','B','C','D','B','Private explanation','statistics_http',?,?)
                """, version, question, category, subcategory, "a".repeat(64), at);
    }

    private void game(Actor actor, UUID savedRule, boolean timed, String outcome) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = new GameSession(entities.getReference(Player.class, actor.playerId()), entities.getReference(GameRuleSet.class, savedRule),
                    timed, UuidCreator.getTimeOrderedEpoch(BASE), List.of(new QuestionSelectionCandidate(question, version, 1, 1, subcategory, "statistics_http")), BASE);
            games.insert(game); games.flush();
            if (outcome.equals("ABANDONED")) game.finishAbandoned(BASE.plusSeconds(5));
            else {
                game.present(1, BASE, BASE.plusSeconds(10));
                game.startAnswering(BASE.plusSeconds(1), timed ? BASE.plusSeconds(31) : null); games.flush();
                if (outcome.equals("WON")) {
                    var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100, 100, true, BASE.plusSeconds(2));
                    entities.persist(answer); game.applyAnswer(answer);
                }
            }
            games.flush();
        });
    }

    @AfterEach void removeOnlyOwnedCatalogAndGames() {
        for (var id : List.of(rule, historicalRule)) {
            jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", id);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE rule_set_id=?
                    """, id);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", id);
            jdbc.update("DELETE FROM game_sessions WHERE rule_set_id=?", id);
        }
        if (question != 0) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private MockHttpServletRequestBuilder read(Actor actor) { return get(PATH).header(HttpHeaders.AUTHORIZATION, actor.authorization()); }

    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isNotBlank().isEqualTo(result.getResponse().getHeader("X-Request-ID"));
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result.getResponse().getCookies()).isEmpty(); assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(body(result).toString()).doesNotContain("Private statistics question", "Private explanation", "playerId", "sessionId",
                "accountId", "authSessionId", "questionVersionId", "email", "password", "credential", "correctAnswer", "selectedOption", "private-fixture-hash");
    }

    private JsonNode success(MvcResult result, UUID scope, String period) {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        var value = data(result);
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("mode", "ruleSetId", "period", "timeZone", "periodStart", "periodEnd", "generatedAt", "timings");
        assertThat(value.get("mode").asString()).isEqualTo("CHALLENGE");
        if (scope == null) assertThat(value.get("ruleSetId").isNull()).isTrue();
        else assertThat(value.get("ruleSetId").asString()).isEqualTo(scope.toString());
        assertThat(value.get("period").asString()).isEqualTo(period);
        assertThat(value.get("timeZone").asString()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(Instant.parse(value.get("generatedAt").asString())).isEqualTo(NOW);
        if (period.equals("ALL_TIME")) {
            assertThat(value.get("periodStart").isNull()).isTrue(); assertThat(value.get("periodEnd").isNull()).isTrue();
        } else {
            assertThat(value.get("periodStart").asString()).isEqualTo("2026-12-06T17:00:00Z");
            assertThat(value.get("periodEnd").asString()).isEqualTo(period.equals("DAY") ? "2026-12-07T17:00:00Z" : "2026-12-13T17:00:00Z");
        }
        var timings = value.get("timings"); assertThat(timings.size()).isEqualTo(2);
        assertThat(timings.get(0).get("timerEnabled").asBoolean()).isTrue(); assertThat(timings.get(1).get("timerEnabled").asBoolean()).isFalse();
        for (var row : timings) {
            assertThat(row.propertyNames()).containsExactlyInAnyOrder("timerEnabled", "sessions", "answers", "lifelines", "reports");
            assertThat(row.get("sessions").propertyNames()).containsExactlyInAnyOrder("created", "finished", "won", "lost", "stopped", "abandoned", "inactivity");
            assertThat(row.get("answers").propertyNames()).containsExactlyInAnyOrder("total", "correct", "wrong", "timeout");
            assertThat(row.get("lifelines").propertyNames()).containsExactlyInAnyOrder("total", "fiftyFifty", "askAudience", "phoneAFriend", "askExperts");
            assertThat(row.get("reports").propertyNames()).containsExactlyInAnyOrder("created", "reviewed", "resolved", "dismissed");
        }
        return value;
    }

    private void error(MvcResult result, String code) {
        envelope(result); assertThat(data(result).isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    @Test void adminReadsNonzeroAllVersionSeparateTimingCountsAndSafeEnvelopeWithoutAnyWritesOrTimeoutReconciliation() throws Exception {
        catalog(); game(actor("GUEST"), rule, true, "WON"); game(actor("PLAYER"), rule, false, "ABANDONED");
        game(admin, historicalRule, true, "OVERDUE");
        var before = snapshot(); var value = success(mvc.perform(read(admin)).andExpect(status().isOk()).andReturn(), null, "ALL_TIME");
        var timed = value.get("timings").get(0); var untimed = value.get("timings").get(1);
        assertThat(timed.get("sessions").get("created").asLong()).isEqualTo(2);
        assertThat(timed.get("sessions").get("won").asLong()).isEqualTo(1); assertThat(timed.get("sessions").get("finished").asLong()).isEqualTo(1);
        assertThat(timed.get("answers").get("correct").asLong()).isEqualTo(1); assertThat(timed.get("answers").get("total").asLong()).isEqualTo(1);
        assertThat(untimed.get("sessions").get("created").asLong()).isEqualTo(1); assertThat(untimed.get("sessions").get("abandoned").asLong()).isEqualTo(1);
        assertThat(untimed.get("answers").get("total").asLong()).isZero(); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"DAY", "WEEK", "ALL_TIME"})
    void typedPeriodAndUppercaseExplicitScopeReturnOnlyThatImmutableRulesCounts(String period) throws Exception {
        catalog(); game(actor("GUEST"), rule, true, "WON"); game(admin, historicalRule, false, "ABANDONED");
        var before = snapshot(); var value = success(mvc.perform(read(admin).queryParam("period", period)
                .queryParam("ruleSetId", historicalRule.toString().toUpperCase(Locale.ROOT))).andExpect(status().isOk()).andReturn(), historicalRule, period);
        assertThat(value.get("timings").get(0).get("sessions").get("created").asLong()).isZero();
        assertThat(value.get("timings").get(1).get("sessions").get("created").asLong()).isEqualTo(1);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void emptyActivityAndKnownEmptyRuleReturnBothZeroGroupsWhileUnknownRuleReturns404() throws Exception {
        var before = snapshot();
        for (var request : List.of(read(admin), read(admin).queryParam("ruleSetId", historicalRule.toString()))) {
            var value = data(mvc.perform(request).andExpect(status().isOk()).andReturn());
            assertThat(value.get("timings").size()).isEqualTo(2);
            for (var row : value.get("timings")) {
                for (String group : List.of("sessions", "answers", "lifelines", "reports")) {
                    row.get(group).properties().forEach(entry -> assertThat(entry.getValue().asLong()).isZero());
                }
            }
        }
        error(mvc.perform(read(admin).queryParam("ruleSetId", new UUID(0, 999).toString())).andExpect(status().isNotFound()).andReturn(), "GAME_RULE_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"anonymous", "cookie", "badToken", "GUEST", "PLAYER", "demoted", "locked", "revoked", "expired"})
    void onlyCurrentAdminWithBearerAndActiveAccountFamilyCanReadStatistics(String kind) throws Exception {
        var request = read(admin); int status = 403; String code = "FORBIDDEN";
        switch (kind) {
            case "anonymous" -> { request = get(PATH); status = 401; code = "UNAUTHENTICATED"; }
            case "cookie" -> { request = get(PATH).cookie(new Cookie(cookies.refreshName(), admin.authorization().substring(7))); status = 401; code = "UNAUTHENTICATED"; }
            case "badToken" -> { request = get(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer malformed"); status = 401; code = "INVALID_TOKEN"; }
            case "GUEST", "PLAYER" -> request = read(actor(kind));
            case "demoted" -> jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?", admin.accountId());
            case "locked" -> jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", admin.accountId());
            case "revoked" -> { jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", admin.familyId()); status = 401; code = "UNAUTHENTICATED"; }
            case "expired" -> { jdbc.update("UPDATE auth_sessions SET expires_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), admin.familyId()); status = 401; code = "UNAUTHENTICATED"; }
            default -> throw new AssertionError(kind);
        }
        var before = snapshot(); error(mvc.perform(request).andExpect(status().is(status)).andReturn(), code); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "duplicatePeriod", "duplicateRule", "blankPeriod", "blankRule", "paddedPeriod", "paddedRule",
            "shortUuid", "badUuid", "badPeriod", "longUuid", "typedBeforeRaw"})
    void strictRawAndTypedFiltersKeepStableErrorsAndConversionPrecedence(String kind) throws Exception {
        var request = read(admin); String code = "INVALID_FILTER";
        switch (kind) {
            case "unknown" -> request.queryParam("timerEnabled", "false");
            case "duplicatePeriod" -> request.queryParam("period", "DAY", "DAY");
            case "duplicateRule" -> request.queryParam("ruleSetId", rule.toString(), rule.toString());
            case "blankPeriod" -> request.queryParam("period", "");
            case "blankRule" -> request.queryParam("ruleSetId", "");
            case "paddedPeriod" -> request.queryParam("period", "ALL_TIME ");
            case "paddedRule" -> request.queryParam("ruleSetId", " " + rule);
            case "shortUuid" -> request.queryParam("ruleSetId", "1-1-1-1-1");
            case "badUuid" -> { request.queryParam("ruleSetId", "bad"); code = "INVALID_REQUEST"; }
            case "badPeriod" -> { request.queryParam("period", "MONTH"); code = "INVALID_REQUEST"; }
            case "longUuid" -> { request.queryParam("ruleSetId", "0" + rule); code = "INVALID_REQUEST"; }
            case "typedBeforeRaw" -> { request.queryParam("unknown", "value").queryParam("period", "MONTH"); code = "INVALID_REQUEST"; }
            default -> throw new AssertionError(kind);
        }
        var before = snapshot(); error(mvc.perform(request).andExpect(status().isBadRequest()).andReturn(), code); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void statisticsDoNotConsumeRedisQuotaAndRemainAvailableDuringRedisFailure() throws Exception {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("fixture"));
        clearInvocations(redis); var before = snapshot();
        success(mvc.perform(read(admin)).andExpect(status().isOk()).andReturn(), null, "ALL_TIME");
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
    }
}
