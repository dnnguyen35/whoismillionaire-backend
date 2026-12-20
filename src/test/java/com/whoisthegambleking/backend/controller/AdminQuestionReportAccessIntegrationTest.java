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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** ADMIN HTTP boundary; existing F39 service/SQL/Clock/admission evidence is reused. */
class AdminQuestionReportAccessIntegrationTest extends AuthenticationHttpSupport {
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

    private void catalogAndRules() {
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, false));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", rule, timestamp);
        jdbc.update("INSERT INTO categories(code) VALUES ('F39_6_HTTP')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F39_6_HTTP'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F39_6_HTTP_1','ACTIVE',1,?,?)", timestamp, timestamp);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F39_6_HTTP_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private report question','A','B','C','D','A','Private explanation','report_http',?,?)
                """, UuidCreator.getTimeOrderedEpoch(NOW), question, category, subcategory, "a".repeat(64), timestamp);
    }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (UUID player : players) {
            jdbc.update("DELETE FROM admin_audit_logs WHERE action='QUESTION_REPORT_REVIEWED' AND target_id IN (SELECT CAST(id AS VARCHAR) FROM question_reports WHERE player_id=?)", player);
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

    private static final String ADMIN_REPORTS = "/api/admin/question-reports";
    private Actor admin;
    private Actor owner;
    private Actor guest;
    private UUID report;
    private UUID other;
    private UUID version;
    private UUID ownerGame;
    private UUID ownerRequest;

    @BeforeEach void reportsAndPrincipals() throws Exception {
        catalogAndRules(); admin = actor("ADMIN"); owner = actor("PLAYER"); guest = actor("GUEST");
        ownerGame = game(owner, true, true); UUID guestGame = game(guest, false, true); ownerRequest = UUID.randomUUID();
        var first = mvc.perform(send(owner, ownerGame, reportBody(ownerRequest, "Owner report"))).andExpect(status().isCreated()).andReturn();
        report = UUID.fromString(data(first).get("id").asString());
        var next = mvc.perform(send(guest, guestGame, reportBody(UUID.randomUUID(), "Guest report"))).andExpect(status().isCreated()).andReturn();
        other = UUID.fromString(data(next).get("id").asString());
        version = jdbc.queryForObject("SELECT question_version_id FROM game_session_questions WHERE session_id=?", UUID.class, ownerGame);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,2,1,1,?,?,'VN','Current replacement','New A','New B','New C','New D','D','Current explanation','report_http',?,?)
                """, UuidCreator.getTimeOrderedEpoch(NOW), question, category, subcategory, "b".repeat(64), timestamp);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED' WHERE id=?", question);
    }
    private String reviewBody(String status, long revision, String note) {
        return json.writeValueAsString(java.util.Map.of("status", status, "expectedRevision", revision, "reviewNote", note));
    }
    private MockHttpServletRequestBuilder review(Actor actor, UUID id, String content) {
        return patch(ADMIN_REPORTS + "/" + id + "/review").header(HttpHeaders.AUTHORIZATION, actor.authorization())
                .contentType(MediaType.APPLICATION_JSON).content(content);
    }
    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID")).isNotBlank();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(result.getResponse().getCookies()).isEmpty(); assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(body(result).toString()).doesNotContain("email", "password", "credential", "fixture-hash", "accountId", "authSessionId", "encounterCommandId", "requestId");
    }
    private void error(MvcResult result, String code) {
        envelope(result); assertThat(body(result).get("data").isNull()).isTrue();
        assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
    }
    private JsonNode detail(MvcResult result) {
        envelope(result); assertThat(body(result).get("error").isNull()).isTrue();
        var data = data(result);
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("id", "playerId", "sessionId", "questionNumber", "questionVersionId", "status", "createdAt", "reviewedAt", "revision", "description", "reviewNote", "reviewerPlayerId", "question");
        assertThat(data.get("question").propertyNames()).containsExactlyInAnyOrder("sourceId", "version", "question", "options", "correctAnswer", "explanation");
        assertThat(data.get("questionVersionId").asString()).isEqualTo(version.toString());
        assertThat(data.get("question").get("version").asInt()).isEqualTo(1);
        assertThat(data.get("question").get("correctAnswer").asString()).isEqualTo("A");
        assertThat(data.get("question").get("question").asString()).isEqualTo("Private report question");
        assertThat(data.get("question").get("explanation").asString()).isEqualTo("Private explanation");
        return data;
    }

    @Test void adminListsFiltersAndReadsFrozenVersionWithoutWritesOrRedisAdmission() throws Exception {
        clearInvocations(redis); var before = snapshot();
        var list = mvc.perform(read(admin, ADMIN_REPORTS)).andExpect(status().isOk()).andReturn(); envelope(list);
        assertThat(data(list).get("totalElements").asLong()).isEqualTo(2); assertThat(data(list).get("size").asInt()).isEqualTo(20);
        assertThat(data(list).get("page").asInt()).isZero();
        var row = data(list).get("content").get(0);
        assertThat(row.propertyNames()).containsExactlyInAnyOrder("id", "playerId", "sessionId", "questionNumber", "questionVersionId", "status", "createdAt", "reviewedAt", "revision");
        var filtered = mvc.perform(read(admin, ADMIN_REPORTS).param("status", "OPEN").param("playerId", owner.playerId().toString().toUpperCase(Locale.ROOT))
                .param("questionVersionId", version.toString().toUpperCase(Locale.ROOT)).param("page", "0").param("size", "1"))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(filtered).get("totalElements").asLong()).isEqualTo(1);
        assertThat(data(filtered).get("content").get(0).get("id").asString()).isEqualTo(report.toString());
        var tail = mvc.perform(read(admin, ADMIN_REPORTS).param("page", "10000").param("size", "100")).andExpect(status().isOk()).andReturn();
        assertThat(data(tail).get("content").size()).isZero(); assertThat(data(tail).get("totalElements").asLong()).isEqualTo(2);
        var result = mvc.perform(read(admin, ADMIN_REPORTS + "/" + report.toString().toUpperCase(Locale.ROOT))).andExpect(status().isOk()).andReturn();
        assertThat(detail(result).get("id").asString()).isEqualTo(report.toString());
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @ParameterizedTest @ValueSource(strings = {"RESOLVED", "DISMISSED"})
    void reviewCommitsRevisionAndSafeAuditWhileOwnerReplayCannotExposePrivateContent(String target) throws Exception {
        clearInvocations(redis); var before = snapshot();
        var reviewed = mvc.perform(review(admin, report, reviewBody(target, 0, "  Private reviewer note  "))).andExpect(status().isOk()).andReturn();
        var data = detail(reviewed); assertThat(data.get("status").asString()).isEqualTo(target);
        assertThat(data.get("revision").asLong()).isEqualTo(1); assertThat(data.get("reviewNote").asString()).isEqualTo("Private reviewer note");
        assertThat(data.get("reviewerPlayerId").asString()).isEqualTo(admin.playerId().toString()); verifyNoInteractions(redis);
        var after = snapshot(); before.forEach((table, rows) -> {
            if (!List.of("QUESTION_REPORTS", "ADMIN_AUDIT_LOGS").contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        assertThat(jdbc.queryForObject("SELECT status FROM question_reports WHERE id=?", String.class, other)).isEqualTo("OPEN");
        var audit = jdbc.queryForMap("SELECT * FROM admin_audit_logs WHERE action='QUESTION_REPORT_REVIEWED' AND target_id=?", report.toString());
        assertThat(audit.get("SUMMARY")).isEqualTo("OPEN -> " + target); assertThat(audit.get("ACTOR_ID")).isEqualTo(admin.playerId().toString());
        assertThat(audit.toString()).doesNotContain("Private reviewer note", "Owner report", "Private report question");
        var ownerRead = mvc.perform(read(owner, REPORTS + "/" + report)).andExpect(status().isOk()).andReturn();
        var replay = mvc.perform(send(owner, ownerGame, reportBody(ownerRequest, "Owner report"))).andExpect(status().isOk()).andReturn();
        assertThat(data(ownerRead)).isEqualTo(data(replay)); assertThat(data(replay).get("status").asString()).isEqualTo(target);
        assertThat(data(replay).propertyNames()).containsExactlyInAnyOrder("id", "sessionId", "questionNumber", "description", "status", "createdAt", "reviewedAt");
        assertThat(body(replay).toString()).doesNotContain("Private reviewer note", "correctAnswer", "explanation", "reviewerPlayerId", "questionVersionId");
        assertThat(snapshot()).isEqualTo(after);
    }

    @Test void staleRevisionAndTerminalStateReturnDifferentConflictsWithoutAnotherAudit() throws Exception {
        mvc.perform(review(admin, report, reviewBody("RESOLVED", 0, "Checked"))).andExpect(status().isOk()); var before = snapshot();
        error(mvc.perform(review(admin, report, reviewBody("DISMISSED", 0, "Again"))).andExpect(status().isConflict()).andReturn(), "CONCURRENT_MODIFICATION");
        error(mvc.perform(review(admin, report, reviewBody("RESOLVED", 1, "Again"))).andExpect(status().isConflict()).andReturn(), "QUESTION_REPORT_STATE_CONFLICT");
        error(mvc.perform(review(admin, report, reviewBody("OPEN", 1, "Reopen"))).andExpect(status().isConflict()).andReturn(), "QUESTION_REPORT_STATE_CONFLICT");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void missingReportUsesSame404ForDetailAndReview() throws Exception {
        var missing = UUID.randomUUID(); var before = snapshot();
        error(mvc.perform(read(admin, ADMIN_REPORTS + "/" + missing)).andExpect(status().isNotFound()).andReturn(), "QUESTION_REPORT_NOT_FOUND");
        error(mvc.perform(review(admin, missing, reviewBody("RESOLVED", 0, "Checked"))).andExpect(status().isNotFound()).andReturn(), "QUESTION_REPORT_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ANONYMOUS", "COOKIE"})
    void nonAdminsCannotListReadOrReviewReports(String role) throws Exception {
        clearInvocations(redis); var before = snapshot();
        var requests = List.of(get(ADMIN_REPORTS), get(ADMIN_REPORTS + "/" + report),
                patch(ADMIN_REPORTS + "/" + report + "/review").contentType(MediaType.APPLICATION_JSON).content(reviewBody("RESOLVED", 0, "Checked")));
        for (var request : requests) {
            if (role.equals("GUEST") || role.equals("PLAYER")) request.header(HttpHeaders.AUTHORIZATION, role.equals("GUEST") ? guest.authorization() : owner.authorization());
            if (role.equals("COOKIE")) request.cookie(new Cookie("access_token", admin.authorization()));
            boolean signed = role.equals("GUEST") || role.equals("PLAYER");
            error(mvc.perform(request).andExpect(status().is(signed ? 403 : 401)).andReturn(), signed ? "FORBIDDEN" : "UNAUTHENTICATED");
        }
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @ParameterizedTest @ValueSource(strings = {"demoted", "locked", "revoked"})
    void currentDatabaseAdminStateOverridesOtherwiseValidSignedClaims(String reason) throws Exception {
        if (reason.equals("demoted")) jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?", admin.accountId());
        if (reason.equals("locked")) jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", admin.accountId());
        if (reason.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp, admin.familyId());
        var before = snapshot(); int status = reason.equals("revoked") ? 401 : 403;
        String code = reason.equals("revoked") ? "UNAUTHENTICATED" : "FORBIDDEN";
        error(mvc.perform(read(admin, ADMIN_REPORTS)).andExpect(status().is(status)).andReturn(), code);
        error(mvc.perform(review(admin, report, reviewBody("RESOLVED", 0, "Checked"))).andExpect(status().is(status)).andReturn(), code);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "duplicate", "trailing", "revision-string", "fraction", "status-number", "note-number", "missing", "blank", "long", "negative", "status"})
    void strictReviewJsonRejectsUnknownFieldsTypesAndBounds(String kind) throws Exception {
        String valid = reviewBody("RESOLVED", 0, "Checked");
        String content = switch (kind) {
            case "unknown" -> valid.replace("}", ",\"reviewerPlayerId\":\"" + admin.playerId() + "\"}");
            case "duplicate" -> valid.replace("}", ",\"reviewNote\":\"Other\"}");
            case "trailing" -> valid + "{}";
            case "revision-string" -> valid.replace("\"expectedRevision\":0", "\"expectedRevision\":\"0\"");
            case "fraction" -> valid.replace("\"expectedRevision\":0", "\"expectedRevision\":0.5");
            case "status-number" -> valid.replace("\"RESOLVED\"", "1");
            case "note-number" -> valid.replace("\"Checked\"", "123");
            case "missing" -> "{}";
            case "blank" -> reviewBody("RESOLVED", 0, "\t ");
            case "long" -> reviewBody("RESOLVED", 0, "x".repeat(1001));
            case "negative" -> reviewBody("RESOLVED", -1, "Checked");
            case "status" -> reviewBody("OTHER", 0, "Checked");
            default -> throw new AssertionError(kind);
        };
        var before = snapshot();
        var result = mvc.perform(review(admin, report, content)).andExpect(status().isBadRequest()).andReturn();
        error(result, List.of("missing", "blank", "long", "negative").contains(kind) ? "VALIDATION_ERROR" : "INVALID_REQUEST");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"sort", "duplicate", "blank", "padded", "length", "short-uuid", "bad-uuid", "status", "number", "range", "detail-query", "review-query", "path", "short-path"})
    void strictQueryAndPathRulesRejectUnsupportedInput(String kind) throws Exception {
        var request = read(admin, ADMIN_REPORTS); String code = "INVALID_FILTER";
        switch (kind) {
            case "sort" -> request.param("sort", "description");
            case "duplicate" -> request.param("page", "0", "1");
            case "blank" -> request.param("status", "");
            case "padded" -> request.param("playerId", " " + owner.playerId());
            case "length" -> request.param("page", "0000000000000");
            case "short-uuid" -> request.param("questionVersionId", "1-1-1-1-1");
            case "bad-uuid" -> { request.param("playerId", "bad"); code = "INVALID_REQUEST"; }
            case "status" -> { request.param("status", "OTHER"); code = "INVALID_REQUEST"; }
            case "number" -> { request.param("size", "NaN"); code = "INVALID_REQUEST"; }
            case "range" -> request.param("page", "10001");
            case "detail-query" -> request = read(admin, ADMIN_REPORTS + "/" + report).param("page", "0");
            case "review-query" -> request = review(admin, report, reviewBody("RESOLVED", 0, "Checked")).param("status", "OPEN");
            case "path" -> { request = read(admin, ADMIN_REPORTS + "/bad"); code = "INVALID_REQUEST"; }
            case "short-path" -> { request = read(admin, ADMIN_REPORTS + "/1-1-1-1-1"); code = "INVALID_REQUEST"; }
            default -> throw new AssertionError(kind);
        }
        var before = snapshot(); error(mvc.perform(request).andExpect(status().isBadRequest()).andReturn(), code); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void adminReadsAndReviewRemainAvailableWithoutConsumingReportQuotaWhenRedisFails() throws Exception {
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("fixture"));
        clearInvocations(redis);
        mvc.perform(read(admin, ADMIN_REPORTS)).andExpect(status().isOk());
        detail(mvc.perform(read(admin, ADMIN_REPORTS + "/" + report)).andExpect(status().isOk()).andReturn());
        detail(mvc.perform(review(admin, report, reviewBody("DISMISSED", 0, "Checked"))).andExpect(status().isOk()).andReturn());
        verifyNoInteractions(redis);
    }
}
