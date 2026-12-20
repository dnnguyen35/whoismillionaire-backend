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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.time.Instant;
import java.util.UUID;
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
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Owner HTTP/strict binding/admission/privacy; internal rule and race matrices remain F39.2–F39.4. */
class QuestionReportAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String ROOT = "/api/game-sessions";
    private static final String REPORTS = "/api/players/me/question-reports";
    @Autowired private GameRuleVersionService versions;
    private final List<UUID> players = new ArrayList<>();
    private long category;
    private long subcategory;
    private long question;
    private UUID rule;
    private final OffsetDateTime timestamp = NOW.atOffset(ZoneOffset.UTC);

    private record Actor(UUID playerId, UUID accountId, UUID familyId, String authorization) {}

    private Actor actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            boolean guest = role.equals("GUEST");
            var player = new Player("Report " + role, AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (!guest) {
                account = new Account(role.toLowerCase(Locale.ROOT) + "-" + player.getId() + "@report-http.test", "fixture-hash", AccountRole.valueOf(role), NOW);
                entities.persist(account); player.linkAccount(account, NOW);
            }
            entities.persist(player); players.add(player.getId());
            var family = new AuthSession(player, guest ? PrincipalType.GUEST : PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(3600));
            entities.persist(family); entities.flush();
            return new Actor(player.getId(), guest ? null : account.getId(), family.getId(), "Bearer " + accessTokens.issue(player, family).value());
        });
    }

    @BeforeEach void catalogAndRules() {
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, false));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", rule, timestamp);
        jdbc.update("INSERT INTO categories(code) VALUES ('F39_5_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F39_5_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F39_5_HTTP_1','ACTIVE',1,?,?)", timestamp, timestamp);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F39_5_HTTP_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private report question','A','B','C','D','A','Private explanation','report_http',?,?)
                """, UuidCreator.getTimeOrderedEpoch(NOW), question, category, subcategory, "a".repeat(64), timestamp);
    }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (UUID player : players) {
            jdbc.update("DELETE FROM question_reports WHERE player_id=?", player);
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE player_id=?
                    """, player);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM game_sessions WHERE player_id=?", player);
        }
        if (question != 0) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
        if (rule != null) {
            jdbc.update("UPDATE game_rule_activations SET rule_set_id=NULL,activated_at=NULL,revision=0 WHERE rule_set_id=?", rule);
            jdbc.update("DELETE FROM game_rule_levels WHERE rule_set_id=?", rule);
            jdbc.update("DELETE FROM game_rule_tiers WHERE rule_set_id=?", rule);
            jdbc.update("DELETE FROM game_rule_sets WHERE id=?", rule);
        }
        for (UUID player : players) {
            var accounts = jdbc.queryForList("SELECT account_id FROM players WHERE id=? AND account_id IS NOT NULL", UUID.class, player);
            jdbc.update("DELETE FROM auth_sessions WHERE player_id=?", player);
            jdbc.update("DELETE FROM players WHERE id=?", player);
            for (UUID account : accounts) jdbc.update("DELETE FROM accounts WHERE id=?", account);
        }
    }


    private String commandId() { return "{\"requestId\":\"" + UUID.randomUUID() + "\"}"; }
    private String reportBody(UUID request, String text) {
        return json.writeValueAsString(java.util.Map.of("requestId", request.toString(), "questionNumber", 1, "description", text));
    }
    private MockHttpServletRequestBuilder send(Actor actor, UUID game, String content) {
        return post(ROOT + "/" + game + "/question-reports").header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(content);
    }
    private UUID game(Actor actor, boolean timed, boolean opened) throws Exception {
        var result = mvc.perform(post(ROOT).header(HttpHeaders.AUTHORIZATION, actor.authorization()).contentType(MediaType.APPLICATION_JSON)
                .content(commandId().replace("}", ",\"timerEnabled\":" + timed + "}"))).andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(data(result).get("sessionId").asString());
        if (opened) mvc.perform(post(ROOT + "/" + id + "/open-question").header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(commandId().replace("}", ",\"questionNumber\":1}"))).andExpect(status().isOk());
        return id;
    }
    private MockHttpServletRequestBuilder read(Actor actor, String path) { return get(path).header(HttpHeaders.AUTHORIZATION, actor.authorization()); }
    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID")).isNotBlank();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(result.getResponse().getCookies()).isEmpty(); assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(body(result).toString()).doesNotContain("Private report question", "Private explanation", "correctAnswer", "correctOption",
                "questionVersionId", "reviewNote", "reviewerPlayerId", "accountId", "authSessionId", "password", "credential", "fixture-hash");
    }
    private JsonNode owner(MvcResult result) {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        var data = data(result);
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("id", "sessionId", "questionNumber", "description", "status", "createdAt", "reviewedAt");
        return data;
    }
    private void error(MvcResult result, String code) {
        envelope(result); assertThat(body(result).get("data").isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void signedRolesCreateReplayAndReadOnlySafeOwnedReportsInBothTimingModes(String role) throws Exception {
        var actor = actor(role); UUID game = game(actor, !role.equals("PLAYER"), true); UUID request = UUID.randomUUID();
        var before = snapshot();
        var created = mvc.perform(send(actor, game, reportBody(request, "  Check wording  "))).andExpect(status().isCreated()).andReturn();
        var report = owner(created); UUID id = UUID.fromString(report.get("id").asString());
        assertThat(id.version()).isEqualTo(7); assertThat(report.get("sessionId").asString()).isEqualTo(game.toString());
        assertThat(report.get("description").asString()).isEqualTo("Check wording"); assertThat(report.get("status").asString()).isEqualTo("OPEN");
        var after = snapshot(); before.forEach((table, rows) -> { if (!table.equals("QUESTION_REPORTS")) assertThat(after.get(table)).as(table).isEqualTo(rows); });
        var replay = mvc.perform(send(actor, game, reportBody(request, "Check wording"))).andExpect(status().isOk()).andReturn();
        assertThat(owner(replay).get("id").asString()).isEqualTo(id.toString());
        var detail = mvc.perform(read(actor, REPORTS + "/" + id.toString().toUpperCase(Locale.ROOT))).andExpect(status().isOk()).andReturn();
        assertThat(owner(detail)).isEqualTo(owner(replay));
        var list = mvc.perform(read(actor, REPORTS).param("status", "OPEN")).andExpect(status().isOk()).andReturn(); envelope(list);
        assertThat(data(list).get("content").size()).isEqualTo(1); assertThat(data(list).get("page").asInt()).isZero();
        assertThat(data(list).get("size").asInt()).isEqualTo(20); assertThat(data(list).get("totalElements").asLong()).isEqualTo(1);
        var tail = mvc.perform(read(actor, REPORTS).param("page", "10000").param("size", "100")).andExpect(status().isOk()).andReturn();
        assertThat(data(tail).get("content").size()).isZero(); assertThat(data(tail).get("totalElements").asLong()).isEqualTo(1);
        assertThat(snapshot()).isEqualTo(after);
    }

    @Test void replayAfterReviewReturnsCurrentStatusWithoutPrivateNoteOrAnswer() throws Exception {
        var actor = actor("GUEST"); var admin = actor("ADMIN"); UUID game = game(actor, false, true); UUID request = UUID.randomUUID();
        var created = mvc.perform(send(actor, game, reportBody(request, "Check"))).andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(data(created).get("id").asString());
        jdbc.update("UPDATE question_reports SET status='RESOLVED',revision=1,reviewed_at=?,reviewer_player_id=?,review_note='Hidden reviewer answer' WHERE id=?", timestamp, admin.playerId(), id);
        var before = snapshot();
        var replay = mvc.perform(send(actor, game, reportBody(request, "Check"))).andExpect(status().isOk()).andReturn();
        assertThat(owner(replay).get("status").asString()).isEqualTo("RESOLVED");
        assertThat(body(replay).toString()).doesNotContain("Hidden reviewer answer"); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void foreignResourcesAndUnopenedQuestionAreHiddenWithoutWrites() throws Exception {
        var owner = actor("PLAYER"); var other = actor("GUEST"); UUID game = game(owner, true, true); UUID unopened = game(other, false, false);
        var created = mvc.perform(send(owner, game, reportBody(UUID.randomUUID(), "Check"))).andExpect(status().isCreated()).andReturn();
        var before = snapshot();
        error(mvc.perform(send(other, game, reportBody(UUID.randomUUID(), "Check"))).andExpect(status().isNotFound()).andReturn(), "GAME_SESSION_NOT_FOUND");
        error(mvc.perform(read(other, REPORTS + "/" + data(created).get("id").asString())).andExpect(status().isNotFound()).andReturn(), "QUESTION_REPORT_NOT_FOUND");
        error(mvc.perform(send(other, unopened, reportBody(UUID.randomUUID(), "Check"))).andExpect(status().isNotFound()).andReturn(), "QUESTION_NOT_ENCOUNTERED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void changedReplayAndDistinctDuplicateReturnStableConflicts() throws Exception {
        var actor = actor("PLAYER"); UUID game = game(actor, true, true); UUID request = UUID.randomUUID();
        mvc.perform(send(actor, game, reportBody(request, "Original"))).andExpect(status().isCreated()); var before = snapshot();
        error(mvc.perform(send(actor, game, reportBody(request, "Changed"))).andExpect(status().isConflict()).andReturn(), "REQUEST_ID_CONFLICT");
        error(mvc.perform(send(actor, game, reportBody(UUID.randomUUID(), "Original"))).andExpect(status().isConflict()).andReturn(), "QUESTION_ALREADY_REPORTED");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked"})
    void currentDatabaseAuthorizationDeniesAnOtherwiseValidSignedToken(String reason) throws Exception {
        var actor = actor("PLAYER"); UUID game = game(actor, true, true);
        if (reason.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp, actor.familyId());
        else jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", actor.accountId());
        var before = snapshot();
        var result = mvc.perform(send(actor, game, reportBody(UUID.randomUUID(), "Check")))
                .andExpect(status().is(reason.equals("revoked") ? 401 : 403)).andReturn();
        error(result, reason.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN"); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anonymousAndCookieOnlyRequestsStillConsumePostAdmissionButCannotReadOrWrite() throws Exception {
        var actor = actor("PLAYER"); UUID game = game(actor, true, true); clearInvocations(redis); var before = snapshot();
        error(mvc.perform(post(ROOT + "/" + game + "/question-reports").contentType(MediaType.APPLICATION_JSON).content("{broken"))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class));
        clearInvocations(redis);
        error(mvc.perform(get(REPORTS).cookie(new Cookie("access_token", actor.authorization())))
                .andExpect(status().isUnauthorized()).andReturn(), "UNAUTHENTICATED");
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "duplicate", "trailing", "number-string", "fraction", "description-number", "missing", "blank", "long", "range", "bad-uuid", "short-uuid"})
    void strictJsonRejectsMalformedTypesUnknownFieldsAndBounds(String kind) throws Exception {
        var actor = actor("GUEST"); UUID game = game(actor, true, true); String valid = reportBody(UUID.randomUUID(), "Check");
        String content = switch (kind) {
            case "unknown" -> valid.replace("}", ",\"questionVersionId\":\"" + UUID.randomUUID() + "\"}");
            case "duplicate" -> valid.replace("}", ",\"description\":\"Other\"}");
            case "trailing" -> valid + "{}";
            case "number-string" -> valid.replace("\"questionNumber\":1", "\"questionNumber\":\"1\"");
            case "fraction" -> valid.replace("\"questionNumber\":1", "\"questionNumber\":1.5");
            case "description-number" -> valid.replace("\"Check\"", "123");
            case "missing" -> "{}";
            case "blank" -> reportBody(UUID.randomUUID(), "\t ");
            case "long" -> reportBody(UUID.randomUUID(), "x".repeat(2001));
            case "range" -> valid.replace("\"questionNumber\":1", "\"questionNumber\":101");
            case "bad-uuid" -> valid.replaceFirst("[0-9a-f]{8}-[0-9a-f-]{27}", "bad");
            case "short-uuid" -> valid.replaceFirst("[0-9a-f]{8}-[0-9a-f-]{27}", "1-1-1-1-1");
            default -> throw new AssertionError(kind);
        };
        var before = snapshot(); clearInvocations(redis);
        var result = mvc.perform(send(actor, game, content)).andExpect(status().isBadRequest()).andReturn();
        error(result, List.of("missing", "blank", "long", "range").contains(kind) ? "VALIDATION_ERROR" : "INVALID_REQUEST");
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"owner", "duplicate", "blank", "padded", "length", "status", "number", "page-high", "size-low", "detail-query", "post-query", "path", "short-path"})
    void queryAndPathValidationRejectsUnsupportedOrMalformedInput(String kind) throws Exception {
        var actor = actor("PLAYER"); UUID game = game(actor, true, true);
        var request = read(actor, REPORTS); String code = "INVALID_FILTER";
        switch (kind) {
            case "owner" -> request.param("playerId", actor.playerId().toString());
            case "duplicate" -> request.param("page", "0", "1");
            case "blank" -> request.param("status", "");
            case "padded" -> request.param("size", " 1");
            case "length" -> request.param("page", "0000000000000");
            case "status" -> { request.param("status", "OTHER"); code = "INVALID_REQUEST"; }
            case "number" -> { request.param("page", "NaN"); code = "INVALID_REQUEST"; }
            case "page-high" -> request.param("page", "10001");
            case "size-low" -> request.param("size", "0");
            case "detail-query" -> request = read(actor, REPORTS + "/" + UUID.randomUUID()).param("page", "0");
            case "post-query" -> request = send(actor, game, reportBody(UUID.randomUUID(), "Check")).param("status", "OPEN");
            case "path" -> { request = read(actor, REPORTS + "/bad"); code = "INVALID_REQUEST"; }
            case "short-path" -> { request = post(ROOT + "/1-1-1-1-1/question-reports").header(HttpHeaders.AUTHORIZATION, actor.authorization()).contentType(MediaType.APPLICATION_JSON).content(reportBody(UUID.randomUUID(), "Check")); code = "INVALID_REQUEST"; }
            default -> throw new AssertionError(kind);
        }
        var before = snapshot(); error(mvc.perform(request).andExpect(status().isBadRequest()).andReturn(), code); assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"limited", "unavailable"})
    void redisDenialPreemptsBadAuthenticationAndBodyWithoutDatabaseWrites(String kind) throws Exception {
        var before = snapshot(); clearInvocations(redis);
        if (kind.equals("limited")) when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class))).thenReturn(List.of(0L, 0L, 1234L));
        else when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("private host"));
        var result = mvc.perform(post(ROOT + "/bad/question-reports").header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
                .contentType(MediaType.APPLICATION_JSON).content("{broken")).andExpect(status().is(kind.equals("limited") ? 429 : 503)).andReturn();
        error(result, kind.equals("limited") ? "RATE_LIMITED" : "RATE_LIMIT_UNAVAILABLE");
        assertThat(result.getResponse().getHeader("Retry-After")).isEqualTo(kind.equals("limited") ? "2" : null);
        assertThat(body(result).toString()).doesNotContain("private host"); assertThat(snapshot()).isEqualTo(before);
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class));
    }

    @Test void admittedReplayCountsAgainAndReadEndpointsRemainAvailableWhenRedisFails() throws Exception {
        var actor = actor("GUEST"); UUID game = game(actor, false, true); UUID request = UUID.randomUUID();
        var created = mvc.perform(send(actor, game, reportBody(request, "Check"))).andExpect(status().isCreated()).andReturn();
        var before = snapshot(); clearInvocations(redis);
        mvc.perform(send(actor, game, reportBody(request, "Check"))).andExpect(status().isOk());
        verify(redis).execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class));
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class))).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("fixture"));
        clearInvocations(redis);
        owner(mvc.perform(read(actor, REPORTS + "/" + data(created).get("id").asString())).andExpect(status().isOk()).andReturn());
        mvc.perform(read(actor, REPORTS)).andExpect(status().isOk()); verifyNoInteractions(redis);
        assertThat(snapshot()).isEqualTo(before);
    }
}
