package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.service.FixedChallengeRuleService;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.service.QuestionImportService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generated ADMIN contracts versus real HTTP/DB; existing suites retain detailed validation and security branches. */
class OpenApiAdministrationIntegrationTest extends AuthenticationHttpSupport {
    private static final String QUESTIONS = "/api/admin/questions";
    private static final String SOURCE = "Q_DOC_ADMIN";
    private static final String RULES = "/api/admin/game-rules";
    private static final String ACTIVATION = RULES + "/activations/{mode}";
    private static final String ACCOUNTS = "/api/admin/accounts/{accountId}/status";
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private QuestionImportService importer;
    @Autowired private FixedChallengeRuleService fixedRules;
    @Autowired private GameRuleVersionService versions;

    private record Route(String path, String method, String success) {}
    private static final List<Route> ROUTES = List.of(new Route(QUESTIONS, "get", "200"),
            new Route(QUESTIONS + "/import", "post", "200"), new Route(QUESTIONS + "/{sourceId}", "get", "200"),
            new Route(QUESTIONS + "/{sourceId}", "put", "200"), new Route(QUESTIONS + "/{sourceId}/versions", "get", "200"),
            new Route(QUESTIONS + "/{sourceId}/status", "patch", "200"), new Route(ACCOUNTS, "patch", "200"),
            new Route(RULES, "get", "200"), new Route(RULES, "post", null), new Route(RULES + "/{ruleSetId}", "get", "200"),
            new Route(ACTIVATION, "get", "200"), new Route(ACTIVATION, "put", null));

    @BeforeEach void seedOnlySyntheticQuestion() {
        assertThat(importer.importJson(json.writeValueAsBytes(List.of(row("Private admin fixture original"))), false, "fixture-admin").created()).isEqualTo(1);
    }

    @AfterEach void removeOnlyOwnQuestionCatalog() {
        var ids = jdbc.queryForList("SELECT id FROM questions WHERE source_id=?", Long.class, SOURCE);
        for (long id : ids) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", id);
            jdbc.update("DELETE FROM questions WHERE id=?", id);
        }
        var categories = jdbc.queryForList("SELECT id FROM categories WHERE code='DOC_ADMIN'", Long.class);
        for (long id : categories) {
            jdbc.update("DELETE FROM subcategories WHERE category_id=?", id);
            jdbc.update("DELETE FROM categories WHERE id=?", id);
        }
    }

    private QuestionImportRequest row(String text) {
        return new QuestionImportRequest(SOURCE, 1, 1, "DOC_ADMIN", "DOC_SUB", "VN", text,
                Map.of("A", "Fixture alpha", "B", "Fixture beta", "C", "Fixture gamma", "D", "Fixture delta"),
                "A", "Private admin fixture explanation", "doc.admin.fixture");
    }

    private MvcResult admin() throws Exception {
        bootstrap.bootstrap("docs-admin@example.invalid", PASSWORD, "Docs administrator");
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "docs-admin@example.invalid", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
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
    private MvcResult read(String auth, String path) throws Exception { return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, auth)).andReturn(); }
    private MvcResult upload(String auth, Object rows, Boolean preview) throws Exception {
        var request = multipart(QUESTIONS + "/import").file(new MockMultipartFile("file", "synthetic.json", "application/json", json.writeValueAsBytes(rows)))
                .header(HttpHeaders.AUTHORIZATION, auth);
        if (preview != null) request.param("preview", preview.toString());
        return mvc.perform(request).andReturn();
    }
    private void envelope(MvcResult result) {
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID"));
        assertThat(result.getResponse().getHeaders("Set-Cookie")).isEmpty();
    }
    private void success(JsonNode spec, String path, String method, int code, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(code); envelope(actual);
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(op(spec, path, method).get("responses").get(Integer.toString(code)).get("content").get("application/json").get("schema").get("$ref").asString())
                .startsWith("#/components/schemas/ApiResponse");
    }
    private void shape(JsonNode schema, JsonNode value) {
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
        assertThat(schema.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(value.propertyNames());
        for (String field : value.propertyNames()) if (value.get(field).isNull()) assertThat(schema.get("properties").get(field).get("anyOf"))
                .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
    }
    private void failure(JsonNode spec, String path, String method, MvcResult actual, int status, String code) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(status); envelope(actual);
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(op(spec, path, method).get("responses").get(Integer.toString(status)).get("x-error-codes")).extracting(JsonNode::asString).contains(code);
    }

    @Test void twelveOperationsUseAdminBearerActualStatusesAndConcreteImport422Data() throws Exception {
        var spec = spec();
        for (var route : ROUTES) {
            var operation = op(spec, route.path(), route.method());
            assertThat(operation.get("security").size()).isEqualTo(1);
            assertThat(operation.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            var successes = assertThat(operation.get("responses").propertyNames()).filteredOn(code -> code.startsWith("2"));
            if (route.success() == null) {
                successes.isEmpty();
                assertThat(operation.get("deprecated").asBoolean()).isTrue();
                assertThat(operation.get("responses").get("409").get("x-error-codes"))
                        .extracting(JsonNode::asString).containsExactly("GAME_RULE_MUTATION_DISABLED");
            } else {
                successes.containsExactly(route.success());
            }
            assertThat(operation.get("summary").asString()).isNotBlank();
            assertThat(operation.get("description").asString()).contains("ADMIN", "no refresh cookie or CSRF", "NOT YET", "Practice is skipped");
            assertThat(operation.get("responses").has("429")).isFalse();
            assertThat(operation.get("responses").has("503")).isFalse();
            for (String code : operation.get("responses").propertyNames()) assertThat(operation.get("responses").get(code).get("headers").propertyNames())
                    .containsExactlyInAnyOrder("X-Request-ID", "Cache-Control");
        }
        for (String path : List.of(QUESTIONS + "/import", QUESTIONS + "/{sourceId}")) {
            var operation = op(spec, path, path.endsWith("import") ? "post" : "put");
            assertThat(operation.get("responses").get("422").get("content").get("application/json").get("schema").get("$ref").asString())
                    .isEqualTo("#/components/schemas/ApiResponseImportReport");
            assertThat(operation.get("responses").get("422").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("IMPORT_VALIDATION_FAILED");
        }
        assertThat(op(spec, QUESTIONS, "get").get("description").asString()).contains("do NOT recheck current persisted");
        assertThat(op(spec, RULES, "get").get("description").asString()).contains("fresh persisted ADMIN");
    }

    @Test void multipartPaginationStrictnessAndNestedRuleSchemasAvoidCrossOperationCollisions() throws Exception {
        var spec = spec(); var schemas = schemas(spec);
        var upload = op(spec, QUESTIONS + "/import", "post");
        assertThat(parameter(upload, "preview").get("default").asBoolean()).isFalse();
        assertThat(upload.get("requestBody").get("required").asBoolean()).isTrue();
        var multipart = upload.get("requestBody").get("content").get("multipart/form-data").get("schema");
        assertThat(multipart.get("properties").get("file").get("format").asString()).isEqualTo("binary");
        assertThat(parameter(op(spec, QUESTIONS, "get"), "page").has("maximum")).isFalse();
        assertThat(parameter(op(spec, QUESTIONS + "/{sourceId}/versions", "get"), "page").has("maximum")).isFalse();
        assertThat(parameter(op(spec, RULES, "get"), "page").get("maximum").asInt()).isEqualTo(10000);
        assertThat(parameter(op(spec, "/api/auth/sessions", "get"), "page").get("maximum").asInt()).isEqualTo(100000);
        assertThat(parameter(op(spec, QUESTIONS, "get"), "sort").get("enum")).extracting(JsonNode::asString).containsExactly("sourceId", "tier", "difficulty", "createdAt");
        assertThat(schemas.get("QuestionBankRow").get("additionalProperties").asBoolean()).isFalse();
        assertThat(schemas.get("QuestionImportRequest").has("additionalProperties")).isFalse();
        assertThat(schemas.get("QuestionStatusRequest").has("additionalProperties")).isFalse();
        assertThat(schemas.get("AccountStatusRequest").get("additionalProperties").asBoolean()).isFalse();
        assertThat(schemas.get("GameRuleRequest").get("additionalProperties").asBoolean()).isFalse();
        assertThat(schemas.get("GameRuleTierRequest").get("properties").propertyNames()).containsExactlyInAnyOrder("questionCount", "answerSeconds");
        assertThat(schemas.get("GameRuleTierResponse").get("properties").propertyNames()).containsExactlyInAnyOrder("tier", "questionCount", "answerSeconds");
        assertThat(schemas.get("GameRuleLevelResponse").get("properties").propertyNames()).containsExactlyInAnyOrder("questionNumber", "score", "guaranteed");
        assertThat(schemas.get("GameRuleLevelRequest").get("properties").get("score").get("format").asString()).isEqualTo("int64");
        assertThat(schemas.has("Tier") || schemas.has("Level")).isFalse();
        assertThat(schemas.get("GameRuleResponse").get("properties").get("tiers").get("items").get("$ref").asString()).endsWith("/GameRuleTierResponse");
        assertThat(schemas.get("GameRuleRequest").get("properties").get("tiers").get("items").get("$ref").asString()).endsWith("/GameRuleTierRequest");
        var cap = schemas.get("GameRuleRequest").get("properties").get("maxPerSubcategory");
        assertThat(cap.get("default").asInt()).isEqualTo(2); assertThat(cap.get("anyOf").get(1).get("type").asString()).isEqualTo("null");
    }

    @Test void importPreviewAndCommitDomainFailuresUse200Or422WithNullableSourceAndNoWrites() throws Exception {
        var spec = spec(); String auth = bearer(admin()); var before = snapshot();
        var preview = upload(auth, List.of(), true); success(spec, QUESTIONS + "/import", "post", 200, preview);
        assertThat(data(preview).get("preview").asBoolean()).isTrue();
        shape(schemas(spec).get("ImportReport"), data(preview));
        shape(schemas(spec).get("ImportError"), data(preview).get("errors").get(0));
        assertThat(data(preview).get("errors").get(0).get("sourceId").isNull()).isTrue();
        var rejected = upload(auth, List.of(), null);
        failure(spec, QUESTIONS + "/import", "post", rejected, 422, "IMPORT_VALIDATION_FAILED");
        assertThat(data(rejected).isNull()).isFalse(); assertThat(data(rejected).get("applied").asBoolean()).isFalse();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void realImportUpdateHistoryAndStatusResponsesMatchDocumentedVersionAndReportShapes() throws Exception {
        var spec = spec(); String auth = bearer(admin());
        var before = snapshot();
        var preview = upload(auth, List.of(row("Private admin fixture second")), true);
        success(spec, QUESTIONS + "/import", "post", 200, preview);
        assertThat(data(preview).get("updated").asInt()).isEqualTo(1); assertThat(snapshot()).isEqualTo(before);
        var committed = upload(auth, List.of(row("Private admin fixture second")), false);
        success(spec, QUESTIONS + "/import", "post", 200, committed); shape(schemas(spec).get("ImportReport"), data(committed));
        var detail = read(auth, QUESTIONS + "/" + SOURCE); success(spec, QUESTIONS + "/{sourceId}", "get", 200, detail);
        shape(schemas(spec).get("QuestionResponse"), data(detail));
        assertThat(data(detail).get("version").asInt()).isEqualTo(2); assertThat(data(detail).get("status").asString()).isEqualTo("ACTIVE");
        var old = read(auth, QUESTIONS + "/" + SOURCE + "?version=1"); success(spec, QUESTIONS + "/{sourceId}", "get", 200, old);
        assertThat(data(old).get("question").asString()).isEqualTo("Private admin fixture original");
        var search = read(auth, QUESTIONS + "?text=fixture&sort=sourceId&direction=asc"); success(spec, QUESTIONS, "get", 200, search);
        assertThat(data(search).get("content").get(0)).isEqualTo(data(detail));
        var history = read(auth, QUESTIONS + "/" + SOURCE + "/versions"); success(spec, QUESTIONS + "/{sourceId}/versions", "get", 200, history);
        assertThat(data(history).get("totalElements").asLong()).isEqualTo(2);
        var status = mvc.perform(patch(QUESTIONS + "/" + SOURCE + "/status").header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}")).andReturn();
        success(spec, QUESTIONS + "/{sourceId}/status", "patch", 200, status);
        assertThat(data(status).get("status").asString()).isEqualTo("ACTIVE");
        var updated = mvc.perform(put(QUESTIONS + "/" + SOURCE).header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(row("Private admin fixture third")))).andReturn();
        success(spec, QUESTIONS + "/{sourceId}", "put", 200, updated); assertThat(data(updated).get("updated").asInt()).isEqualTo(1);
        var current = read(auth, QUESTIONS + "/" + SOURCE);
        assertThat(data(current).get("version").asInt()).isEqualTo(3); assertThat(data(current).get("status").asString()).isEqualTo("DRAFT");
    }

    @Test void documentedDisabledWritesPreserveFixedActivationAndHistoricalReadSchemas() throws Exception {
        var spec = spec(); String auth = bearer(admin()); String activePath = RULES + "/activations/CHALLENGE";
        UUID fixedId = fixedRules.initialize();
        var initial = read(auth, activePath); success(spec, ACTIVATION, "get", 200, initial);
        shape(schemas(spec).get("GameRuleActivationResponse"), data(initial));
        assertThat(data(initial).get("ruleSetId").asString()).isEqualTo(fixedId.toString());
        var definition = new LinkedHashMap<String, Object>(Map.of("tiers", List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(1, 60)),
                "levels", List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true), new GameRuleRequest.Level(500L, false)),
                "presentationSeconds", 10, "inactivitySeconds", 86400, "timedAllowed", true, "untimedAllowed", true, "defaultTimerEnabled", true));
        definition.put("maxPerSubcategory", null);
        var before = snapshot();
        var denied = mvc.perform(post(RULES).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(definition))).andReturn();
        failure(spec, RULES, "post", denied, 409, "GAME_RULE_MUTATION_DISABLED");
        assertThat(snapshot()).isEqualTo(before);
        String id = versions.create(json.readValue(json.writeValueAsString(definition), GameRuleRequest.class)).toString();
        var rule = read(auth, RULES + "/" + id); success(spec, RULES + "/{ruleSetId}", "get", 200, rule);
        shape(schemas(spec).get("GameRuleResponse"), data(rule));
        assertThat(data(rule).get("maxPerSubcategory").asInt()).isEqualTo(2);
        for (var tier : data(rule).get("tiers")) shape(schemas(spec).get("GameRuleTierResponse"), tier);
        for (var level : data(rule).get("levels")) shape(schemas(spec).get("GameRuleLevelResponse"), level);
        var list = read(auth, RULES); success(spec, RULES, "get", 200, list);
        shape(schemas(spec).get("GameRuleSummaryResponse"), data(list).get("content").get(0));
        var selected = snapshot();
        for (long revision : List.of(0L, 1L)) {
            var activation = mvc.perform(put(activePath).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("ruleSetId", id, "expectedRevision", revision)))).andReturn();
            failure(spec, ACTIVATION, "put", activation, 409, "GAME_RULE_MUTATION_DISABLED");
        }
        var same = mvc.perform(put(activePath).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("ruleSetId", fixedId, "expectedRevision", 1)))).andReturn();
        failure(spec, ACTIVATION, "put", same, 409, "GAME_RULE_MUTATION_DISABLED");
        assertThat(data(read(auth, activePath))).isEqualTo(data(initial));
        assertThat(snapshot()).isEqualTo(selected);
    }

    @Test void accountStatusChangesReturnSafeMetadataAndSameStatusIsNoOp() throws Exception {
        var spec = spec(); register(); String auth = bearer(admin());
        UUID account = jdbc.queryForObject("SELECT id FROM accounts WHERE email='member@example.test'", UUID.class);
        String path = "/api/admin/accounts/" + account + "/status";
        var locked = mvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}")).andReturn();
        success(spec, ACCOUNTS, "patch", 200, locked); shape(schemas(spec).get("AccountStatusResponse"), data(locked));
        assertThat(data(locked).get("status").asString()).isEqualTo("LOCKED");
        var before = snapshot();
        var noop = mvc.perform(patch(path).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}")).andReturn();
        success(spec, ACCOUNTS, "patch", 200, noop); assertThat(data(noop)).isEqualTo(data(locked)); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void documentedJwtOnlyQuestionBoundaryDiffersFromFreshRuleAndAccountFamilyChecks() throws Exception {
        var spec = spec(); var actor = admin(); String auth = bearer(actor);
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", UUID.fromString(data(actor).get("authSessionId").asString()));
        var before = snapshot();
        success(spec, QUESTIONS, "get", 200, read(auth, QUESTIONS));
        failure(spec, RULES, "get", read(auth, RULES), 403, "FORBIDDEN");
        UUID account = jdbc.queryForObject("SELECT id FROM accounts WHERE email='docs-admin@example.invalid'", UUID.class);
        var denied = mvc.perform(patch("/api/admin/accounts/" + account + "/status").header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}")).andReturn();
        failure(spec, ACCOUNTS, "patch", denied, 403, "FORBIDDEN"); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void documentationFetchDoesNotWriteOrCallRedisLeakBankSecretsOrLeaveBrokenRefs() throws Exception {
        var actor = admin(); var before = snapshot(); clearInvocations(redis);
        var spec = spec(); assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        assertThat(spec.toString()).doesNotContain("Private admin fixture", PASSWORD, data(actor).get("accessToken").asString(), actor.getResponse().getCookie(cookies.refreshName()).getValue());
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
