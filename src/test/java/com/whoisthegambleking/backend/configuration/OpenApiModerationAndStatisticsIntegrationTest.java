package com.whoisthegambleking.backend.configuration;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Privileged projections and event-window schemas against real HTTP/DB; existing suites retain detailed branch matrices. */
class OpenApiModerationAndStatisticsIntegrationTest extends AuthenticationHttpSupport {
    private static final String REPORTS = "/api/admin/question-reports";
    private static final String STATS = "/api/admin/statistics";
    @Autowired private GameRuleVersionService versions;
    @Autowired private AdminBootstrapService bootstrap;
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F41_MODERATION_DOCS')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F41_MODERATION_DOCS'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'DOCS')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F41_MODERATION_DOCS_1','ACTIVE',1,?,?)", at, at);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F41_MODERATION_DOCS_1'", Long.class);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private moderation question','A','B','C','D','A','Private moderation explanation','f41_moderation_docs',?,?)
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
    private JsonNode models(JsonNode spec) { return spec.get("components").get("schemas"); }
    private MvcResult admin() throws Exception {
        bootstrap.bootstrap("moderation-docs@example.invalid", PASSWORD, "Documentation administrator");
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "moderation-docs@example.invalid", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
    }
    private MvcResult call(String auth, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, auth)).andReturn();
    }
    private MvcResult command(String auth, String path, Object payload) throws Exception {
        return call(auth, post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)));
    }
    private MvcResult review(String auth, String id, String target, long revision, String note) throws Exception {
        return call(auth, patch(REPORTS + "/" + id + "/review").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("status", target, "expectedRevision", revision, "reviewNote", note))));
    }
    private String game(String auth, boolean timed) throws Exception {
        var created = command(auth, "/api/game-sessions", Map.of("requestId", UUID.randomUUID(), "timerEnabled", timed));
        assertThat(created.getResponse().getStatus()).isEqualTo(201); String id = data(created).get("sessionId").asString();
        assertThat(command(auth, "/api/game-sessions/" + id + "/open-question", Map.of("requestId", UUID.randomUUID(), "questionNumber", 1)).getResponse().getStatus()).isEqualTo(200);
        return id;
    }
    private String report(String auth, String game) throws Exception {
        var result = command(auth, "/api/game-sessions/" + game + "/question-reports", Map.of("requestId", UUID.randomUUID(), "questionNumber", 1, "description", "Private submitted report"));
        assertThat(result.getResponse().getStatus()).isEqualTo(201); return data(result).get("id").asString();
    }
    private void shape(JsonNode model, JsonNode value) {
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(model.get("properties").propertyNames());
        assertThat(model.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(value.propertyNames());
        for (String field : value.propertyNames()) if (value.get(field).isNull()) assertThat(model.get("properties").get(field).get("anyOf"))
                .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
    }
    private void success(JsonNode spec, String path, String method, String model, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
        assertThat(actual.getResponse().getHeader("Cache-Control")).contains("no-store"); assertThat(actual.getResponse().getHeaders("Set-Cookie")).isEmpty();
        assertThat(op(spec, path, method).get("responses").get("200").get("content").get("application/json").get("schema").get("$ref").asString())
                .isEqualTo("#/components/schemas/ApiResponse" + model);
        shape(models(spec).get(model), data(actual));
    }
    private void failure(JsonNode spec, String path, String method, MvcResult actual, int status, String code) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(status); assertThat(body(actual).get("data").isNull()).isTrue();
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(op(spec, path, method).get("responses").get(Integer.toString(status)).get("x-error-codes")).extracting(JsonNode::asString).contains(code);
    }

    @Test void fourOperationsDescribeAdminSecurityExactErrorsStrictReviewAndIndependentPagination() throws Exception {
        var spec = spec();
        for (var route : List.of(List.of(REPORTS, "get"), List.of(REPORTS + "/{reportId}", "get"), List.of(REPORTS + "/{reportId}/review", "patch"), List.of(STATS, "get"))) {
            var operation = op(spec, route.get(0), route.get(1));
            assertThat(operation.get("tags")).extracting(JsonNode::asString).containsExactly(route.get(0).equals(STATS) ? "Admin Statistics" : "Admin Question Reports");
            assertThat(operation.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            assertThat(operation.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2")).containsExactly("200");
            assertThat(operation.get("responses").has("429") || operation.get("responses").has("503")).isFalse();
            assertThat(operation.get("description").asString()).contains("UNAUTHENTICATED (401)", "FORBIDDEN (403)", "No refresh cookie or CSRF", "conversion runs first", "F41.9", "Practice is skipped");
            for (String status : operation.get("responses").propertyNames()) assertThat(operation.get("responses").get(status).get("headers").propertyNames())
                    .containsExactlyInAnyOrder("X-Request-ID", "Cache-Control");
        }
        var review = op(spec, REPORTS + "/{reportId}/review", "patch"); assertThat(review.get("requestBody").get("required").asBoolean()).isTrue();
        assertThat(review.get("responses").get("409").get("x-error-codes")).extracting(JsonNode::asString)
                .containsExactlyInAnyOrder("CONCURRENT_MODIFICATION", "QUESTION_REPORT_STATE_CONFLICT");
        var request = models(spec).get("QuestionReportReviewRequest");
        assertThat(request.get("additionalProperties").asBoolean()).isFalse();
        assertThat(request.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("status", "expectedRevision", "reviewNote");
        assertThat(request.get("properties").get("reviewNote").get("maxLength").asInt()).isEqualTo(1000);
        assertThat(request.get("properties").get("reviewNote").get("description").asString()).contains("UTF-16", "outer strip");
        assertThat(request.get("properties").get("status").get("enum")).extracting(JsonNode::asString).containsExactly("OPEN", "RESOLVED", "DISMISSED");
        assertThat(request.get("properties").get("expectedRevision").has("default")).isFalse();
        for (var parameter : op(spec, REPORTS, "get").get("parameters")) if (parameter.get("name").asString().equals("page"))
            assertThat(parameter.get("schema").get("maximum").asInt()).isEqualTo(10000);
        for (var parameter : op(spec, "/api/auth/sessions", "get").get("parameters")) if (parameter.get("name").asString().equals("page"))
            assertThat(parameter.get("schema").get("maximum").asInt()).isEqualTo(100000);
        var timings = models(spec).get("AdminStatisticsResponse").get("properties").get("timings");
        assertThat(timings.get("minItems").asInt()).isEqualTo(2); assertThat(timings.get("maxItems").asInt()).isEqualTo(2);
    }

    @Test void historicalAdminDetailReviewAndOwnerPrivacyMatchDocumentedProjectionAndConflicts() throws Exception {
        var spec = spec(); String owner = bearer(guest()); String game = game(owner, true); String id = report(owner, game); String auth = bearer(admin());
        UUID savedVersion = jdbc.queryForObject("SELECT question_version_id FROM question_reports WHERE id=?", UUID.class, UUID.fromString(id));
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                SELECT ?,question_id,2,tier,difficulty,category_id,subcategory_id,region,'Replacement question',option_a,option_b,option_c,option_d,
                    'D','Replacement explanation',concept_key,?,created_at FROM question_versions WHERE id=?
                """, UuidCreator.getTimeOrderedEpoch(NOW), "b".repeat(64), savedVersion);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED' WHERE id=?", question);
        var detail = call(auth, get(REPORTS + "/" + id)); success(spec, REPORTS + "/{reportId}", "get", "AdminQuestionReportDetailResponse", detail);
        assertThat(data(detail).get("reviewNote").isNull()).isTrue(); shape(models(spec).get("ReportedQuestionResponse"), data(detail).get("question"));
        assertThat(data(detail).get("question").get("question").asString()).isEqualTo("Private moderation question");
        assertThat(data(detail).get("question").get("correctAnswer").asString()).isEqualTo("A");
        var list = call(auth, get(REPORTS).queryParam("questionVersionId", savedVersion.toString()));
        success(spec, REPORTS, "get", "PageResponseAdminQuestionReportResponse", list);
        shape(models(spec).get("AdminQuestionReportResponse"), data(list).get("content").get(0));
        assertThat(data(list).get("content").get(0).has("description")).isFalse();
        var reviewed = review(auth, id, "RESOLVED", 0, "  Private  review note  "); success(spec, REPORTS + "/{reportId}/review", "patch", "AdminQuestionReportDetailResponse", reviewed);
        assertThat(data(reviewed).get("reviewNote").asString()).isEqualTo("Private  review note"); assertThat(data(reviewed).get("revision").asLong()).isEqualTo(1);
        assertThat(data(reviewed).get("reviewerPlayerId").asString()).isEqualTo(decoder.decode(auth.substring(7)).getSubject());
        var before = snapshot();
        failure(spec, REPORTS + "/{reportId}/review", "patch", review(auth, id, "RESOLVED", 0, "Again"), 409, "CONCURRENT_MODIFICATION");
        failure(spec, REPORTS + "/{reportId}/review", "patch", review(auth, id, "RESOLVED", 1, "Again"), 409, "QUESTION_REPORT_STATE_CONFLICT");
        var owned = call(owner, get("/api/players/me/question-reports/" + id)); assertThat(owned.getResponse().getStatus()).isEqualTo(200);
        shape(models(spec).get("QuestionReportResponse"), data(owned));
        assertThat(data(owned).get("status").asString()).isEqualTo("RESOLVED");
        assertThat(body(owned).toString()).doesNotContain("reviewNote", "reviewerPlayerId", "correctAnswer", "explanation", "questionVersionId", "Private  review note");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void statisticsUseEventTimeAcrossOldSessionCreationAndVietnamDayWeekWindows() throws Exception {
        var spec = spec(); String owner = bearer(guest()); String game = game(owner, false); String id = report(owner, game); String auth = bearer(admin());
        assertThat(review(auth, id, "DISMISSED", 0, "Checked").getResponse().getStatus()).isEqualTo(200);
        jdbc.update("UPDATE game_sessions SET created_at=? WHERE id=?", NOW.minusSeconds(8 * 86400).atOffset(ZoneOffset.UTC), UUID.fromString(game));
        assertThat(command(owner, "/api/game-sessions/" + game + "/abandon", Map.of("requestId", UUID.randomUUID())).getResponse().getStatus()).isEqualTo(200);
        var before = snapshot(); clearInvocations(redis);
        for (String period : List.of("DAY", "WEEK")) {
            var result = call(auth, get(STATS).queryParam("period", period).queryParam("ruleSetId", rule.toString()));
            success(spec, STATS, "get", "AdminStatisticsResponse", result); var value = data(result);
            assertThat(value.get("timeZone").asString()).isEqualTo("Asia/Ho_Chi_Minh");
            // Fixed NOW is Monday, 2026-12-07 in Vietnam; DAY and WEEK share their start.
            assertThat(value.get("periodStart").asString()).isEqualTo("2026-12-06T17:00:00Z");
            assertThat(value.get("periodEnd").asString()).isEqualTo(period.equals("DAY") ? "2026-12-07T17:00:00Z" : "2026-12-13T17:00:00Z");
            assertThat(value.get("generatedAt").asString()).isEqualTo(NOW.toString());
            var timed = value.get("timings").get(0); var untimed = value.get("timings").get(1);
            assertThat(timed.get("timerEnabled").asBoolean()).isTrue(); assertThat(untimed.get("timerEnabled").asBoolean()).isFalse();
            assertThat(timed.get("sessions").get("finished").asLong()).isZero();
            assertThat(untimed.get("sessions").get("created").asLong()).isZero();
            assertThat(untimed.get("sessions").get("finished").asLong()).isEqualTo(1); assertThat(untimed.get("sessions").get("abandoned").asLong()).isEqualTo(1);
            assertThat(untimed.get("reports").get("created").asLong()).isEqualTo(1); assertThat(untimed.get("reports").get("dismissed").asLong()).isEqualTo(1);
            for (var timing : value.get("timings")) {
                shape(models(spec).get("Timing"), timing);
                for (String group : List.of("Sessions", "Answers", "Lifelines", "Reports")) shape(models(spec).get(group), timing.get(Character.toLowerCase(group.charAt(0)) + group.substring(1)));
            }
        }
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @Test void defaultAllVersionsAndKnownEmptyRuleReturnTwoZeroGroupsWithRequiredNullBounds() throws Exception {
        var spec = spec(); String auth = bearer(admin()); var before = snapshot(); clearInvocations(redis);
        for (var request : List.of(get(STATS), get(STATS).queryParam("ruleSetId", rule.toString()))) {
            var result = call(auth, request); success(spec, STATS, "get", "AdminStatisticsResponse", result);
            assertThat(data(result).get("period").asString()).isEqualTo("ALL_TIME");
            assertThat(data(result).get("periodStart").isNull()).isTrue(); assertThat(data(result).get("periodEnd").isNull()).isTrue();
            assertThat(data(result).get("timings").size()).isEqualTo(2);
            for (var timing : data(result).get("timings")) for (String group : List.of("sessions", "answers", "lifelines", "reports"))
                for (var count : timing.get(group)) assertThat(count.asLong()).isZero();
        }
        failure(spec, STATS, "get", call(auth, get(STATS).queryParam("ruleSetId", UUID.randomUUID().toString())), 404, "GAME_RULE_NOT_FOUND");
        var empty = call(auth, get(REPORTS).queryParam("playerId", UUID.randomUUID().toString())); success(spec, REPORTS, "get", "PageResponseAdminQuestionReportResponse", empty);
        assertThat(data(empty).get("content")).isEmpty(); assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @Test void strictReviewRawFiltersAndTypedConversionPrecedenceUseDocumentedFailures() throws Exception {
        var spec = spec(); String auth = bearer(admin()); String id = UUID.randomUUID().toString(); var before = snapshot();
        failure(spec, REPORTS + "/{reportId}", "get", call(auth, get(REPORTS + "/" + id)), 404, "QUESTION_REPORT_NOT_FOUND");
        failure(spec, REPORTS + "/{reportId}/review", "patch", review(auth, id, "RESOLVED", 0, "Checked"), 404, "QUESTION_REPORT_NOT_FOUND");
        failure(spec, REPORTS + "/{reportId}/review", "patch", call(auth, patch(REPORTS + "/" + id + "/review").contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"RESOLVED\",\"expectedRevision\":0,\"reviewNote\":\"Checked\",\"reviewerPlayerId\":\"" + id + "\"}")), 400, "INVALID_REQUEST");
        failure(spec, REPORTS, "get", call(auth, get(REPORTS).queryParam("page", "0", "1")), 400, "INVALID_FILTER");
        failure(spec, STATS, "get", call(auth, get(STATS).queryParam("unknown", "x").queryParam("period", "MONTH")), 400, "INVALID_REQUEST");
        failure(spec, STATS, "get", call(auth, get(STATS).queryParam("ruleSetId", "1-1-1-1-1")), 400, "INVALID_FILTER");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void revokedFamilyReturns401AndPersistedLockedAdminReturns403DespiteSignedClaims() throws Exception {
        var spec = spec(); var actor = admin(); String auth = bearer(actor); UUID account = UUID.fromString(decoder.decode(auth.substring(7)).getClaimAsString("accountId"));
        jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", account);
        var before = snapshot(); failure(spec, STATS, "get", call(auth, get(STATS)), 403, "FORBIDDEN"); assertThat(snapshot()).isEqualTo(before);
        jdbc.update("UPDATE accounts SET status='ACTIVE',revision=revision+1 WHERE id=?", account);
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", UUID.fromString(data(actor).get("authSessionId").asString()));
        before = snapshot(); clearInvocations(redis);
        failure(spec, STATS, "get", call(auth, get(STATS)), 401, "UNAUTHENTICATED");
        failure(spec, REPORTS, "get", call(auth, get(REPORTS)), 401, "UNAUTHENTICATED");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @Test void documentationDoesNotFetchLivePrivilegedContentWriteDataOrUseRedisAndAllRefsResolve() throws Exception {
        String owner = bearer(guest()); String game = game(owner, true); String id = report(owner, game); var actor = admin(); String auth = bearer(actor);
        assertThat(review(auth, id, "RESOLVED", 0, "Private documentation note").getResponse().getStatus()).isEqualTo(200);
        var before = snapshot(); clearInvocations(redis); var spec = spec(); assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        assertThat(spec.toString()).doesNotContain("Private moderation question", "Private moderation explanation", "Private submitted report", "Private documentation note", PASSWORD,
                data(actor).get("accessToken").asString(), actor.getResponse().getCookie(cookies.refreshName()).getValue());
        refs(spec, spec);
    }
    private void refs(JsonNode root, JsonNode node) {
        if (node.isObject() && node.has("$ref")) {
            String ref = node.get("$ref").asString(); assertThat(ref).startsWith("#/"); assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
        }
        if (node.isContainer()) for (var child : node) refs(root, child);
    }
}
