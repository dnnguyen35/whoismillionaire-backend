package com.whoisthegambleking.backend.configuration;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.OffsetDateTime;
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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generated contracts versus real HTTP state/reveal boundaries; business branches stay in gameplay suites. */
class OpenApiGameplayIntegrationTest extends AuthenticationHttpSupport {
    private static final String BASE = "/api/game-sessions";
    private static final String OWNED = BASE + "/{sessionId}";
    @Autowired private GameRuleVersionService versions;
    private UUID ruleId;
    private long category;
    private long subcategory;
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

    @BeforeEach void catalogAndSavedRule() {
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, 86400, true, true, false));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'", ruleId, timestamp);
        jdbc.update("INSERT INTO categories(code) VALUES ('F41_GAMEPLAY_DOCS')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F41_GAMEPLAY_DOCS'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'DOCS')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int tier = 1; tier <= 2; tier++) {
            String source = "F41_DOC_" + tier;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,?,?,?,?, 'VN',?,'Fixture A','Fixture B','Fixture C','Fixture D','A',?,?,?,?)
                    """, UuidCreator.getTimeOrderedEpoch(NOW), question, tier, tier == 1 ? 1 : 4, category, subcategory,
                    "Private fixture question " + tier, "Private fixture explanation " + tier, "f41_docs_" + tier, "a".repeat(64), timestamp);
        }
    }

    @AfterEach void removeOwnCatalogAndGameFixtures() {
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", ruleId);
        jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", ruleId);
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,
                    answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,
                    result=NULL,finished_at=NULL WHERE rule_set_id=?
                """, ruleId);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", ruleId);
        jdbc.update("DELETE FROM game_sessions WHERE rule_set_id=?", ruleId);
        jdbc.update("DELETE FROM question_versions WHERE category_id=?", category);
        jdbc.update("DELETE FROM questions WHERE source_id IN ('F41_DOC_1','F41_DOC_2')");
        jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }

    private JsonNode operation(JsonNode spec, String suffix, String method) {
        return spec.get("paths").get(suffix.isEmpty() ? BASE : OWNED + suffix).get(method);
    }

    private MvcResult command(String bearer, String session, String suffix, Map<String, Object> payload) throws Exception {
        return mvc.perform(post(BASE + (session == null ? "" : "/" + session + suffix))
                .header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload))).andReturn();
    }

    private MvcResult read(String bearer, String session, String suffix) throws Exception {
        return mvc.perform(get(BASE + "/" + session + suffix).header(HttpHeaders.AUTHORIZATION, bearer)).andReturn();
    }

    private Map<String, Object> questionCommand(int number) {
        return Map.of("requestId", UUID.randomUUID(), "questionNumber", number);
    }

    private void matches(JsonNode spec, String suffix, String method, String schemaName, MvcResult actual) {
        String code = suffix.isEmpty() ? "201" : "200";
        var documented = operation(spec, suffix, method).get("responses").get(code);
        assertThat(actual.getResponse().getStatus()).isEqualTo(Integer.parseInt(code));
        assertThat(documented.get("content").get("application/json").get("schema").get("$ref").asString())
                .isEqualTo("#/components/schemas/ApiResponse" + schemaName);
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
        var schema = spec.get("components").get("schemas").get(schemaName);
        assertThat(data(actual).propertyNames()).containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
        assertThat(schema.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(data(actual).propertyNames());
        for (String field : data(actual).propertyNames()) {
            if (data(actual).get(field).isNull()) {
                assertThat(schema.get("properties").get(field).get("anyOf")).as("nullable %s.%s", schemaName, field)
                        .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
            }
        }
        if (!suffix.isEmpty()) assertThat(actual.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(actual.getResponse().getHeaders("Set-Cookie")).isEmpty();
    }

    @Test void nineOperationsHaveBearerStatusesSpecificErrorsAndNoInventedRoutes() throws Exception {
        var spec = spec();
        var routes = Map.of("", "post", "/open-question", "post", "/current-question", "get", "/start-answering", "post",
                "/answers", "post", "/answers/{questionNumber}", "get", "/stop", "post", "/abandon", "post", "/result", "get");
        for (var route : routes.entrySet()) {
            var op = operation(spec, route.getKey(), route.getValue());
            assertThat(op.get("security").size()).isEqualTo(1);
            assertThat(op.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            assertThat(op.get("tags")).extracting(JsonNode::asString).containsExactly("Challenge");
            assertThat(op.get("summary").asString()).isNotBlank();
            assertThat(op.get("description").asString()).contains("Ownership is checked before replay", "No refresh cookie or CSRF");
            assertThat(op.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2"))
                    .containsExactly(route.getKey().isEmpty() ? "201" : "200");
            assertThat(op.get("responses").has("429")).isFalse();
            for (String status : op.get("responses").propertyNames()) {
                assertThat(op.get("responses").get(status).get("headers").propertyNames()).containsExactlyInAnyOrder("X-Request-ID", "Cache-Control");
            }
        }
        assertThat(operation(spec, "", "post").get("description").asString()).contains("rule's default", "201", "Practice is not implemented", "not yet completed");
        assertThat(operation(spec, "/answers", "post").get("responses").get("409").get("x-error-codes"))
                .extracting(JsonNode::asString).contains("REQUEST_ID_CONFLICT", "GAME_ANSWER_EXPIRED", "GAME_OPTION_ELIMINATED");
        assertThat(operation(spec, "/answers/{questionNumber}", "get").get("responses").get("404").get("x-error-codes"))
                .extracting(JsonNode::asString).containsExactlyInAnyOrder("GAME_SESSION_NOT_FOUND", "GAME_ANSWER_NOT_FOUND");
        assertThat(operation(spec, "/result", "get").get("responses").get("409").get("x-error-codes"))
                .extracting(JsonNode::asString).contains("GAME_SESSION_STATE_CONFLICT");
        assertThat(spec.get("paths").propertyNames()).noneMatch(path -> path.contains("practice") || path.equals(BASE + "/active"));
    }

    @Test void playerRulesAndAvailabilityHaveConcreteBearerContractsAndDocumentStateEligibility() throws Exception {
        var spec = spec();
        for (String path : List.of("/api/game-rules/current", OWNED + "/rules", OWNED + "/lifelines")) {
            var op = spec.get("paths").get(path).get("get");
            assertThat(op.get("security").size()).isEqualTo(1);
            assertThat(op.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            assertThat(op.get("tags").get(0).asString()).isEqualTo(path.endsWith("lifelines") ? "Lifelines" : "Challenge");
            assertThat(op.get("responses").propertyNames()).filteredOn(code -> code.startsWith("2")).containsExactly("200");
            assertThat(op.get("responses").get("200").get("content").get("application/json").get("schema").get("$ref").asString())
                    .isEqualTo("#/components/schemas/ApiResponse" + (path.endsWith("lifelines")
                            ? "GameLifelineAvailabilityResponse" : "PlayerGameRulesResponse"));
            assertThat(op.get("responses").get("401").get("x-error-codes")).extracting(JsonNode::asString)
                    .contains("UNAUTHENTICATED", "INVALID_TOKEN");
            assertThat(op.get("description").asString()).contains("No refresh cookie or CSRF", "no-store");
        }
        assertThat(spec.get("paths").get(OWNED + "/rules").get("get").get("description").asString())
                .contains("Never substitutes", "legacy");
        assertThat(spec.get("paths").get(OWNED + "/lifelines").get("get").get("description").asString())
                .contains("question6", "five correct", "GAME_LIFELINE_CONTENT_UNAVAILABLE", "exactly expiresAt", "not command receipts");
        var schemas = spec.get("components").get("schemas");
        for (String name : List.of("PlayerGameRulesResponse", "PayoutRules", "LifelineRule", "GameLifelineAvailabilityResponse", "LifelineState")) {
            assertThat(schemas.get(name).get("required")).extracting(JsonNode::asString)
                    .containsExactlyInAnyOrderElementsOf(schemas.get(name).get("properties").propertyNames());
        }
        assertThat(schemas.get("LifelineState").get("properties").propertyNames())
                .containsExactlyInAnyOrder("type", "used", "unlocked", "eligible", "unlockQuestionNumber");
        for (String field : List.of("questionNumber", "expiresAt")) {
            assertThat(schemas.get("GameLifelineAvailabilityResponse").get("properties").get(field).get("anyOf"))
                    .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
        }
        String auth = bearer(guest());
        var preview = mvc.perform(get("/api/game-rules/current").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(status().isOk()).andReturn();
        assertThat(preview.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(body(preview).get("traceId").asString()).isEqualTo(preview.getResponse().getHeader("X-Request-ID"));
        assertThat(data(preview).propertyNames()).containsExactlyInAnyOrderElementsOf(schemas.get("PlayerGameRulesResponse").get("properties").propertyNames());
        assertThat(data(preview).get("rules").get("ruleSetId").asString()).isEqualTo(ruleId.toString());
        assertThat(data(preview).toString()).doesNotContain("questionText", "correctOption", "explanation", "systemKey");
    }

    @Test void schemasPreserveStrictRequestsRuleDefaultsStateNullabilityAndSafeQuestionShape() throws Exception {
        var schemas = spec().get("components").get("schemas");
        for (String name : List.of("GameSessionCreateRequest", "GameQuestionCommandRequest", "GameAnswerRequest", "GameExitRequest")) {
            assertThat(schemas.get(name).get("additionalProperties").asBoolean()).isFalse();
            assertThat(schemas.get(name).get("properties").get("requestId").get("format").asString()).isEqualTo("uuid");
        }
        var create = schemas.get("GameSessionCreateRequest");
        assertThat(create.get("required")).extracting(JsonNode::asString).containsExactly("requestId");
        var timer = create.get("properties").get("timerEnabled");
        assertThat(timer.get("description").asString()).contains("saved rule default", "no universal true default");
        assertThat(timer.has("default")).isFalse();
        assertThat(timer.get("anyOf").get(1).get("type").asString()).isEqualTo("null");
        var answer = schemas.get("GameAnswerRequest");
        assertThat(answer.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("requestId", "questionNumber", "selectedOption");
        assertThat(answer.get("properties").get("selectedOption").get("pattern").asString()).isEqualTo("[A-D]");
        assertThat(answer.get("properties").get("questionNumber").get("minimum").asInt()).isEqualTo(1);
        assertThat(answer.get("properties").get("questionNumber").get("maximum").asInt()).isEqualTo(100);
        var question = schemas.get("GameQuestionResponse");
        assertThat(question.get("properties").propertyNames()).containsExactlyInAnyOrder("questionText", "optionA", "optionB", "optionC", "optionD");
        assertThat(schemas.get("GameAnswerResponse").get("properties").get("score").get("format").asString()).isEqualTo("int64");
        assertThat(schemas.get("GamePresentationResponse").get("properties").get("expiresAt").get("description").asString()).contains("exactly expiresAt", "untimed");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void realTimedAndUntimedFlowMatchesSchemasOriginalReceiptsRevealAndFinalResult(boolean timed) throws Exception {
        var spec = spec(); String auth = bearer(guest());
        var payload = Map.<String, Object>of("requestId", UUID.randomUUID(), "timerEnabled", timed);
        var created = command(auth, null, "", payload);
        matches(spec, "", "post", "GameSessionCreatedResponse", created);
        String session = data(created).get("sessionId").asString();
        assertThat(data(command(auth, null, "", payload))).isEqualTo(data(created));
        var current = read(auth, session, "/current-question");
        matches(spec, "/current-question", "get", "GamePresentationResponse", current);
        assertThat(data(current).get("question").isNull()).isTrue();
        var openPayload = questionCommand(1);
        var opened = command(auth, session, "/open-question", openPayload);
        matches(spec, "/open-question", "post", "GamePresentationResponse", opened);
        assertThat(data(opened).get("phase").asString()).isEqualTo("PRESENTING");
        assertThat(data(opened).get("expiresAt").isNull()).isTrue();
        assertThat(data(opened).get("presentationExpiresAt").asString()).isEqualTo(NOW.plusSeconds(10).toString());
        assertThat(data(opened).get("question").propertyNames()).containsExactlyInAnyOrderElementsOf(
                spec.get("components").get("schemas").get("GameQuestionResponse").get("properties").propertyNames());
        assertThat(opened.getResponse().getContentAsString()).doesNotContain("Private fixture explanation", "correctOption", "questionVersionId");
        var started = command(auth, session, "/start-answering", questionCommand(1));
        matches(spec, "/start-answering", "post", "GamePresentationResponse", started);
        assertThat(data(started).get("phase").asString()).isEqualTo("QUESTION_ACTIVE");
        assertThat(data(started).get("expiresAt").isNull()).isEqualTo(!timed);
        var answerPayload = Map.<String, Object>of("requestId", UUID.randomUUID(), "questionNumber", 1, "selectedOption", "A");
        var answered = command(auth, session, "/answers", answerPayload);
        matches(spec, "/answers", "post", "GameAnswerResponse", answered);
        assertThat(data(answered).get("correctOption").asString()).isEqualTo("A");
        assertThat(data(answered).get("explanation").asString()).isEqualTo("Private fixture explanation 1");
        assertThat(data(answered).get("phase").asString()).isEqualTo("BETWEEN_QUESTIONS");
        assertThat(data(command(auth, session, "/open-question", openPayload))).isEqualTo(data(opened));
        assertThat(data(command(auth, session, "/answers", answerPayload))).isEqualTo(data(answered));
        var retrieved = read(auth, session, "/answers/1");
        matches(spec, "/answers/{questionNumber}", "get", "GameAnswerResponse", retrieved);
        assertThat(data(retrieved)).isEqualTo(data(answered));
        var stopped = command(auth, session, "/stop", Map.of("requestId", UUID.randomUUID()));
        matches(spec, "/stop", "post", "GameSessionResultResponse", stopped);
        assertThat(data(stopped).get("result").asString()).isEqualTo("STOPPED");
        assertThat(data(stopped).get("score").asLong()).isEqualTo(100L);
        assertThat(data(stopped).get("won").asBoolean()).isFalse();
        var result = read(auth, session, "/result");
        matches(spec, "/result", "get", "GameSessionResultResponse", result);
        assertThat(data(result)).isEqualTo(data(stopped));
    }

    @Test void omittedTimingUsesFalseRuleDefaultAndEarlyAbandonReturnsDocumentedNullsAndReplay() throws Exception {
        var spec = spec(); String auth = bearer(guest());
        var created = command(auth, null, "", Map.of("requestId", UUID.randomUUID()));
        matches(spec, "", "post", "GameSessionCreatedResponse", created);
        assertThat(data(created).get("timerEnabled").asBoolean()).isFalse();
        String session = data(created).get("sessionId").asString();
        var payload = Map.<String, Object>of("requestId", UUID.randomUUID());
        var abandoned = command(auth, session, "/abandon", payload);
        matches(spec, "/abandon", "post", "GameSessionResultResponse", abandoned);
        assertThat(data(abandoned).get("result").asString()).isEqualTo("ABANDONED");
        assertThat(data(abandoned).get("questionNumber").isNull()).isTrue();
        assertThat(data(abandoned).get("lastAnsweredAt").isNull()).isTrue();
        assertThat(data(abandoned).get("score").asLong()).isZero();
        assertThat(data(command(auth, session, "/abandon", payload))).isEqualTo(data(abandoned));
    }

    @Test void dueGetReconcilesTimeoutWithNullableSelectedOptionAndSavedDeadline() throws Exception {
        var spec = spec(); String auth = bearer(guest());
        var created = command(auth, null, "", Map.of("requestId", UUID.randomUUID(), "timerEnabled", true));
        String session = data(created).get("sessionId").asString();
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='PRESENTING',current_question_number=1,
                    presented_at=?,presentation_expires_at=?,revision=revision+1 WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(60), timestamp.minusSeconds(50), UUID.fromString(session));
        var current = read(auth, session, "/current-question");
        matches(spec, "/current-question", "get", "GamePresentationResponse", current);
        assertThat(data(current).get("phase").asString()).isEqualTo("FINISHED");
        var answer = read(auth, session, "/answers/1");
        matches(spec, "/answers/{questionNumber}", "get", "GameAnswerResponse", answer);
        assertThat(data(answer).get("outcome").asString()).isEqualTo("TIMEOUT");
        assertThat(data(answer).get("selectedOption").isNull()).isTrue();
        assertThat(data(answer).get("answeredAt").asString()).isEqualTo(NOW.minusSeconds(20).toString());
        assertThat(data(answer).get("expiresAt")).isEqualTo(data(answer).get("answeredAt"));
    }

    @Test void actualMissingAnswerActiveResultAndForeignReplayUseDocumentedFailureCodes() throws Exception {
        var spec = spec(); String auth = bearer(guest());
        var created = command(auth, null, "", Map.of("requestId", UUID.randomUUID()));
        String session = data(created).get("sessionId").asString();
        var payload = questionCommand(1);
        command(auth, session, "/open-question", payload);
        var missing = read(auth, session, "/answers/1");
        failure(spec, "/answers/{questionNumber}", "get", missing, 404, "GAME_ANSWER_NOT_FOUND");
        assertThat(missing.getResponse().getContentAsString()).doesNotContain("Private fixture explanation", "correctOption");
        failure(spec, "/result", "get", read(auth, session, "/result"), 409, "GAME_SESSION_STATE_CONFLICT");
        failure(spec, "/open-question", "post", command(bearer(guest()), session, "/open-question", payload), 404, "GAME_SESSION_NOT_FOUND");
        failure(spec, "/start-answering", "post", command(auth, session, "/start-answering", payload), 409, "REQUEST_ID_CONFLICT");
    }

    private void failure(JsonNode spec, String suffix, String method, MvcResult actual, int status, String code) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(status);
        assertThat(body(actual).get("data").isNull()).isTrue();
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(operation(spec, suffix, method).get("responses").get(Integer.toString(status)).get("x-error-codes"))
                .extracting(JsonNode::asString).contains(code);
    }

    @Test void docFetchHasNoWritesExternalCallsOrLiveContentAndKeepsLocalRefsResolvable() throws Exception {
        var mine = guest(); var before = snapshot(); clearInvocations(redis);
        var spec = spec();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        assertThat(spec.toString()).doesNotContain("Private fixture question", "Private fixture explanation", PASSWORD,
                data(mine).get("accessToken").asString(), mine.getResponse().getCookie(cookies.refreshName()).getValue());
        checkRefs(spec, spec);
    }

    private void checkRefs(JsonNode root, JsonNode node) {
        if (node.isObject() && node.has("$ref")) {
            String ref = node.get("$ref").asString();
            assertThat(ref).startsWith("#/");
            assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
        }
        if (node.isContainer()) for (var child : node) checkRefs(root, child);
    }
}
