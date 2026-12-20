package com.whoisthegambleking.backend.configuration;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Documentation/real HTTP correspondence; existing query/report suites retain business and concurrency matrices. */
class OpenApiPlayerQueriesIntegrationTest extends AuthenticationHttpSupport {
    private static final String CATEGORIES = "/api/question-categories";
    private static final String HISTORY = "/api/game-sessions/history";
    private static final String SUMMARY = "/api/players/me/achievements";
    private static final String BOARD = "/api/leaderboard";
    private static final String REPORTS = "/api/players/me/question-reports";
    private static final String SUBMIT = "/api/game-sessions/{sessionId}/question-reports";
    @Autowired private GameRuleVersionService versions;
    private UUID rule;
    private long category;
    private long subcategory;
    private long question;

    @BeforeEach void oneQuestionAndRule() {
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, false));
        var at = NOW.atOffset(ZoneOffset.UTC);
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", rule, at);
        jdbc.update("INSERT INTO categories(code) VALUES ('F41_QUERY_DOCS')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F41_QUERY_DOCS'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'DOCS')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F41_QUERY_DOCS_1','ACTIVE',1,?,?)", at, at);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F41_QUERY_DOCS_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private query fixture question','A','B','C','D','A','Private query explanation','f41_query_docs',?,?)
                """, UuidCreator.getTimeOrderedEpoch(NOW), question, category, subcategory, "a".repeat(64), at);
    }

    @AfterEach void removeOwnCatalogAndGames() {
        for (String table : List.of("question_reports", "game_presentation_commands", "game_answers")) {
            jdbc.update("DELETE FROM " + table + " WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", rule);
        }
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,
                    answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,
                    result=NULL,finished_at=NULL WHERE rule_set_id=?
                """, rule);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", rule);
        jdbc.update("DELETE FROM game_sessions WHERE rule_set_id=?", rule);
        jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
        jdbc.update("DELETE FROM questions WHERE id=?", question);
        jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }

    private JsonNode op(JsonNode spec, String path, String method) { return spec.get("paths").get(path).get(method); }
    private JsonNode schemas(JsonNode spec) { return spec.get("components").get("schemas"); }
    private JsonNode parameter(JsonNode operation, String name) {
        for (var parameter : operation.get("parameters")) if (parameter.get("name").asString().equals(name)) return parameter.get("schema");
        throw new AssertionError("Missing parameter " + name);
    }

    private MvcResult read(String auth, String path) throws Exception {
        return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andReturn();
    }

    private MvcResult command(String auth, String path, Map<String, Object> payload) throws Exception {
        return mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload))).andReturn();
    }

    private String game(String auth, boolean timed, boolean opened) throws Exception {
        var created = command(auth, "/api/game-sessions", Map.of("requestId", UUID.randomUUID(), "timerEnabled", timed));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        String id = data(created).get("sessionId").asString();
        if (opened) assertThat(command(auth, "/api/game-sessions/" + id + "/open-question",
                Map.of("requestId", UUID.randomUUID(), "questionNumber", 1)).getResponse().getStatus()).isEqualTo(200);
        return id;
    }

    private void success(JsonNode spec, String path, String method, int status, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(status);
        var response = op(spec, path, method).get("responses").get(Integer.toString(status));
        assertThat(response.get("content").get("application/json").get("schema").get("$ref").asString()).startsWith("#/components/schemas/ApiResponse");
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
        if (!path.equals(CATEGORIES)) assertThat(actual.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(actual.getResponse().getHeaders("Set-Cookie")).isEmpty();
        assertThat(body(actual).toString()).doesNotContain("Private query fixture question", "Private query explanation", "correctOption", "reviewNote", "questionVersionId");
    }

    private void shape(JsonNode schema, JsonNode value) {
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
        assertThat(schema.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(value.propertyNames());
        for (String name : value.propertyNames()) if (value.get(name).isNull()) assertThat(schema.get("properties").get(name).get("anyOf"))
                .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
    }

    @Test void sevenOperationsDistinguishPublicAuthSuccessStatusesAndPostOnlyQuotaErrors() throws Exception {
        var spec = spec();
        for (String path : List.of(CATEGORIES, HISTORY, SUMMARY, BOARD, REPORTS, REPORTS + "/{reportId}", SUBMIT)) {
            boolean submit = path.equals(SUBMIT); var operation = op(spec, path, submit ? "post" : "get");
            if (path.equals(CATEGORIES)) assertThat(operation.get("security").isEmpty()).isTrue();
            else {
                assertThat(operation.get("security").size()).isEqualTo(1);
                assertThat(operation.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            }
            assertThat(operation.get("summary").asString()).isNotBlank();
            assertThat(operation.get("description").asString()).contains("Practice is skipped", "NOT YET DONE");
            assertThat(operation.get("responses").has("429")).isEqualTo(submit);
            assertThat(operation.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2"))
                    .containsExactlyInAnyOrderElementsOf(submit ? List.of("200", "201") : List.of("200"));
            for (String code : operation.get("responses").propertyNames()) assertThat(operation.get("responses").get(code).get("headers").has("Set-Cookie")).isFalse();
        }
        var submit = op(spec, SUBMIT, "post");
        assertThat(submit.get("responses").get("429").get("headers").get("Retry-After").get("$ref").asString()).endsWith("/RetryAfter");
        assertThat(submit.get("responses").get("503").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("RATE_LIMIT_UNAVAILABLE");
        assertThat(submit.get("description").asString()).contains("CURRENT moderation status", "before Bearer", "2000 UTF-16");
        assertThat(op(spec, BOARD, "get").get("responses").get("503").get("x-error-codes"))
                .extracting(JsonNode::asString).containsExactly("GAME_RULE_UNAVAILABLE");
    }

    @Test void queryBoundsDefaultsAndNullableSchemasAreSpecificToEachOperation() throws Exception {
        var spec = spec(); var schemas = schemas(spec);
        for (String path : List.of(HISTORY, BOARD, REPORTS)) {
            var operation = op(spec, path, "get");
            assertThat(parameter(operation, "page").get("maximum").asInt()).isEqualTo(10000);
            assertThat(parameter(operation, "page").get("default").asInt()).isZero();
            assertThat(parameter(operation, "size").get("minimum").asInt()).isEqualTo(1);
            assertThat(parameter(operation, "size").get("maximum").asInt()).isEqualTo(100);
            assertThat(parameter(operation, "size").get("default").asInt()).isEqualTo(20);
        }
        assertThat(parameter(op(spec, "/api/auth/sessions", "get"), "page").get("maximum").asInt()).isEqualTo(100000);
        assertThat(parameter(op(spec, HISTORY, "get"), "timerEnabled").has("default")).isFalse();
        assertThat(parameter(op(spec, BOARD, "get"), "timerEnabled").get("default").asBoolean()).isTrue();
        assertThat(parameter(op(spec, BOARD, "get"), "period").get("default").asString()).isEqualTo("ALL_TIME");
        assertThat(parameter(op(spec, REPORTS + "/{reportId}", "get"), "reportId").get("format").asString()).isEqualTo("uuid");
        assertThat(op(spec, SUMMARY, "get").path("parameters").isEmpty()).isTrue();
        for (String field : List.of("periodStart", "periodEnd")) assertThat(schemas.get("LeaderboardResponse").get("properties").get(field).get("anyOf").get(1).get("type").asString()).isEqualTo("null");
        assertThat(schemas.get("QuestionReportResponse").get("properties").get("reviewedAt").get("anyOf").get(1).get("type").asString()).isEqualTo("null");
        assertThat(schemas.get("QuestionReportResponse").get("properties").propertyNames()).containsExactlyInAnyOrder("id", "sessionId", "questionNumber", "description", "status", "createdAt", "reviewedAt");
        var request = schemas.get("QuestionReportCreateRequest");
        assertThat(request.get("additionalProperties").asBoolean()).isFalse();
        assertThat(request.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("requestId", "questionNumber", "description");
        assertThat(request.get("properties").get("description").get("maxLength").asInt()).isEqualTo(2000);
        assertThat(schemas.get("LeaderboardEntryResponse").get("properties").get("rank").get("format").asString()).isEqualTo("int64");
    }

    @Test void publicCategoryAndEmptyOwnedQueriesMatchSchemasAndTwoTimingGroupsWithoutWrites() throws Exception {
        var spec = spec(); String auth = bearer(guest()); var before = snapshot(); clearInvocations(redis);
        var categories = mvc.perform(get(CATEGORIES)).andExpect(status().isOk()).andReturn();
        success(spec, CATEGORIES, "get", 200, categories);
        JsonNode mine = null;
        for (var row : data(categories)) if (row.get("id").asLong() == category) mine = row;
        assertThat(mine).isNotNull(); shape(schemas(spec).get("CategoryResponse"), mine);
        shape(schemas(spec).get("SubcategoryResponse"), mine.get("subcategories").get(0));
        var summary = read(auth, SUMMARY); success(spec, SUMMARY, "get", 200, summary);
        assertThat(data(summary).size()).isEqualTo(2);
        assertThat(data(summary).get(0).get("timerEnabled").asBoolean()).isTrue();
        assertThat(data(summary).get(1).get("timerEnabled").asBoolean()).isFalse();
        for (var group : data(summary)) {
            shape(schemas(spec).get("PlayerAchievementResponse"), group);
            assertThat(group.get("completedCount").asLong()).isZero(); assertThat(group.get("rules").isEmpty()).isTrue();
        }
        for (String path : List.of(HISTORY, REPORTS)) {
            var empty = read(auth, path); success(spec, path, "get", 200, empty);
            assertThat(data(empty).get("content").isEmpty()).isTrue();
            assertThat(data(empty).get("totalElements").asLong()).isZero();
        }
        var board = read(auth, BOARD); success(spec, BOARD, "get", 200, board);
        shape(schemas(spec).get("LeaderboardResponse"), data(board));
        assertThat(data(board).get("entries").get("content").isEmpty()).isTrue();
        assertThat(data(board).get("timerEnabled").asBoolean()).isTrue();
        assertThat(data(board).get("periodStart").isNull()).isTrue();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void finalizedHistorySummaryAndBoardKeepTimingRuleAndCalendarSemantics(boolean timed) throws Exception {
        var spec = spec(); var account = register(); String auth = bearer(account); String session = game(auth, timed, true);
        assertThat(command(auth, "/api/game-sessions/" + session + "/start-answering", Map.of("requestId", UUID.randomUUID(), "questionNumber", 1)).getResponse().getStatus()).isEqualTo(200);
        assertThat(command(auth, "/api/game-sessions/" + session + "/answers", Map.of("requestId", UUID.randomUUID(), "questionNumber", 1, "selectedOption", "A")).getResponse().getStatus()).isEqualTo(200);
        var before = snapshot(); clearInvocations(redis);
        var history = read(auth, HISTORY + "?timerEnabled=" + timed + "&result=WON"); success(spec, HISTORY, "get", 200, history);
        var terminal = data(history).get("content").get(0); shape(schemas(spec).get("GameSessionResultResponse"), terminal);
        assertThat(terminal.get("sessionId").asString()).isEqualTo(session);
        var summary = read(auth, SUMMARY); success(spec, SUMMARY, "get", 200, summary);
        var group = data(summary).get(timed ? 0 : 1); shape(schemas(spec).get("PlayerAchievementResponse"), group);
        assertThat(group.get("completedCount").asLong()).isEqualTo(1); assertThat(group.get("winCount").asLong()).isEqualTo(1);
        var achievement = group.get("rules").get(0); shape(schemas(spec).get("RuleAchievementResponse"), achievement);
        assertThat(achievement.get("bestScore").asLong()).isEqualTo(100);
        var board = read(auth, BOARD + "?timerEnabled=" + timed + "&period=WEEK"); success(spec, BOARD, "get", 200, board);
        shape(schemas(spec).get("LeaderboardResponse"), data(board));
        assertThat(data(board).get("ruleSetId").asString()).isEqualTo(rule.toString());
        assertThat(data(board).get("periodStart").asString()).isEqualTo("2026-12-06T17:00:00Z");
        assertThat(data(board).get("periodEnd").asString()).isEqualTo("2026-12-13T17:00:00Z");
        var entry = data(board).get("entries").get("content").get(0); shape(schemas(spec).get("LeaderboardEntryResponse"), entry);
        assertThat(entry.get("playerId")).isEqualTo(data(account).get("player").get("playerId"));
        assertThat(entry.get("rank").asLong()).isEqualTo(1); assertThat(entry.get("score").asLong()).isEqualTo(100);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @Test void reportCreateReplayReadAndOwnerIsolationMatchDocumentedStatusAndSafeShape() throws Exception {
        var spec = spec(); String auth = bearer(guest()); String session = game(auth, false, true);
        var payload = Map.<String, Object>of("requestId", UUID.randomUUID(), "questionNumber", 1, "description", "  Check wording  ");
        String path = "/api/game-sessions/" + session + "/question-reports";
        var created = command(auth, path, payload); success(spec, SUBMIT, "post", 201, created);
        shape(schemas(spec).get("QuestionReportResponse"), data(created));
        assertThat(data(created).get("description").asString()).isEqualTo("Check wording");
        assertThat(data(created).get("reviewedAt").isNull()).isTrue();
        var replay = command(auth, path, payload); success(spec, SUBMIT, "post", 200, replay);
        assertThat(data(replay)).isEqualTo(data(created));
        String reportId = data(created).get("id").asString();
        var before = snapshot(); clearInvocations(redis);
        var detail = read(auth, REPORTS + "/" + reportId); success(spec, REPORTS + "/{reportId}", "get", 200, detail);
        assertThat(data(detail)).isEqualTo(data(created));
        var list = read(auth, REPORTS + "?status=OPEN"); success(spec, REPORTS, "get", 200, list);
        assertThat(data(list).get("content").get(0)).isEqualTo(data(created));
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        String other = bearer(guest()); before = snapshot();
        failure(spec, REPORTS + "/{reportId}", "get", read(other, REPORTS + "/" + reportId), 404, "QUESTION_REPORT_NOT_FOUND");
        failure(spec, SUBMIT, "post", command(other, path, payload), 404, "GAME_SESSION_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void typedConversionRawFiltersAndMissingRuleUseTheirDocumentedDistinctErrors() throws Exception {
        var spec = spec(); String auth = bearer(guest()); var before = snapshot();
        failure(spec, HISTORY, "get", read(auth, HISTORY + "?page=bad"), 400, "INVALID_REQUEST");
        failure(spec, HISTORY, "get", read(auth, HISTORY + "?page=10001"), 400, "INVALID_FILTER");
        failure(spec, SUMMARY, "get", read(auth, SUMMARY + "?page=0"), 400, "INVALID_FILTER");
        failure(spec, BOARD, "get", read(auth, BOARD + "?ruleSetId=" + UUID.randomUUID()), 404, "GAME_RULE_NOT_FOUND");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void postQuotaPreemptsInvalidBearerAndBodyWhileReadsBypassRedis() throws Exception {
        var spec = spec(); String auth = bearer(guest()); var before = snapshot();
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(List.of(0L, 0L, 1234L));
        var limited = mvc.perform(post("/api/game-sessions/bad/question-reports").header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
                .contentType(MediaType.APPLICATION_JSON).content("{broken")).andReturn();
        failure(spec, SUBMIT, "post", limited, 429, "RATE_LIMITED");
        assertThat(limited.getResponse().getHeader("Retry-After")).isEqualTo("2");
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("fixture-only"));
        var unavailable = mvc.perform(post("/api/game-sessions/bad/question-reports").header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
                .contentType(MediaType.APPLICATION_JSON).content("{broken")).andReturn();
        failure(spec, SUBMIT, "post", unavailable, 503, "RATE_LIMIT_UNAVAILABLE");
        clearInvocations(redis);
        success(spec, REPORTS, "get", 200, read(auth, REPORTS)); verifyNoInteractions(redis);
        assertThat(snapshot()).isEqualTo(before);
    }

    private void failure(JsonNode spec, String path, String method, MvcResult actual, int status, String code) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(status);
        assertThat(body(actual).get("data").isNull()).isTrue();
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(op(spec, path, method).get("responses").get(Integer.toString(status)).get("x-error-codes"))
                .extracting(JsonNode::asString).contains(code);
    }

    @Test void docFetchDoesNotWriteOrUseRedisExposeLiveContentOrAddPracticeRoutes() throws Exception {
        var mine = guest(); var before = snapshot(); clearInvocations(redis);
        var spec = spec();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        assertThat(spec.toString()).doesNotContain("Private query fixture question", "Private query explanation", PASSWORD,
                data(mine).get("accessToken").asString(), mine.getResponse().getCookie(cookies.refreshName()).getValue());
        assertThat(spec.get("paths").propertyNames()).noneMatch(path -> path.contains("practice") || path.equals("/api/game-sessions/active"));
        checkRefs(spec, spec);
    }

    private void checkRefs(JsonNode root, JsonNode node) {
        if (node.isObject() && node.has("$ref")) {
            String ref = node.get("$ref").asString(); assertThat(ref).startsWith("#/");
            assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
        }
        if (node.isContainer()) for (var child : node) checkRefs(root, child);
    }
}
