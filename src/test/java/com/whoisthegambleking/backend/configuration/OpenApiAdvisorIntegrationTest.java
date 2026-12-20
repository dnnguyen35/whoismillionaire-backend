package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.ArrayList;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generated advisor contracts against real HTTP/DB; existing suites retain full policy/rollback/concurrency matrices. */
class OpenApiAdvisorIntegrationTest extends AuthenticationHttpSupport {
    private static final String ADVISORS = "/api/admin/advisors";
    private static final String TEXT = "/api/admin/advisor-responses";
    private record Route(String path, String method, String code) {}
    private static final List<Route> ROUTES = List.of(new Route(ADVISORS, "post", "201"), new Route(ADVISORS, "get", "200"),
            new Route(ADVISORS + "/{advisorId}", "get", "200"), new Route(ADVISORS + "/{advisorId}/enabled", "put", "200"),
            new Route(ADVISORS + "/{advisorId}/responses", "get", "200"), new Route(TEXT, "post", "201"),
            new Route(TEXT + "/{responseId}", "get", "200"), new Route(TEXT + "/{responseId}/approve", "post", "200"),
            new Route(TEXT + "/{responseId}/disable", "post", "200"));
    @Autowired private AdminBootstrapService bootstrap;
    private final List<UUID> advisorIds = new ArrayList<>();
    private long category;
    private long subcategory;
    private long question;
    private UUID historicalVersion;

    @BeforeEach void historicalQuestionFixture() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var cat = new Category("DOC_ADVISOR"); entities.persist(cat); category = cat.getId();
            var sub = new Subcategory(cat, "TEXT"); entities.persist(sub); subcategory = sub.getId();
            var owner = new Question("Q_DOC_ADVISOR", NOW); entities.persist(owner); question = owner.getId();
            var data = new QuestionImportRequest("Q_DOC_ADVISOR", 1, 1, "DOC_ADVISOR", "TEXT", "VN", "Private advisor fixture old",
                    Map.of("A", "First", "B", "Second", "C", "Third", "D", "Fourth"), "A", "Private advisor explanation", "doc.advisor");
            var old = new QuestionVersion(owner, cat, sub, data, "a".repeat(64), NOW); entities.persist(old); historicalVersion = old.getId();
            owner.nextVersion(NOW);
            var current = new QuestionVersion(owner, cat, sub, data, "b".repeat(64), NOW); entities.persist(current);
        });
    }

    @AfterEach void removeOnlyOwnFixtures() {
        for (UUID id : advisorIds) {
            jdbc.update("DELETE FROM advisor_responses WHERE advisor_id=?", id);
            jdbc.update("DELETE FROM advisors WHERE id=?", id);
        }
        jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
        jdbc.update("DELETE FROM questions WHERE id=?", question);
        jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private MvcResult admin() throws Exception {
        bootstrap.bootstrap("advisor-docs@example.invalid", PASSWORD, "Documentation administrator");
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "advisor-docs@example.invalid", "password", PASSWORD))))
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
    private MvcResult send(String auth, String path, Object payload) throws Exception {
        return mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload))).andReturn();
    }
    private MvcResult enabled(String auth, UUID id, boolean value, long revision) throws Exception {
        return mvc.perform(put(ADVISORS + "/" + id + "/enabled").header(HttpHeaders.AUTHORIZATION, auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("enabled", value, "expectedRevision", revision)))).andReturn();
    }
    private MvcResult advisor(String auth) throws Exception {
        var created = send(auth, ADVISORS, Map.of("displayName", "  Example  advisor  "));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        advisorIds.add(UUID.fromString(data(created).get("advisorId").asString())); return created;
    }
    private MvcResult draft(String auth, UUID id, String role) throws Exception {
        return send(auth, TEXT, Map.of("advisorId", id, "questionVersionId", historicalVersion, "role", role,
                "suggestedOption", "B", "contentText", "  Private  advisor text  "));
    }
    private void envelope(MvcResult actual) {
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
        assertThat(actual.getResponse().getHeaders("Set-Cookie")).isEmpty();
    }
    private void success(JsonNode spec, String path, String method, String model, int code, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(code); envelope(actual);
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(op(spec, path, method).get("responses").get(Integer.toString(code)).get("content").get("application/json").get("schema").get("$ref").asString())
                .isEqualTo("#/components/schemas/ApiResponse" + model);
        assertThat(actual.getResponse().getHeader("Cache-Control")).contains("no-store");
        shape(schemas(spec).get(model), data(actual));
    }
    private void shape(JsonNode model, JsonNode value) {
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(model.get("properties").propertyNames());
        assertThat(model.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(value.propertyNames());
        for (String field : value.propertyNames()) if (value.get(field).isNull()) assertThat(model.get("properties").get(field).get("anyOf"))
                .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
    }
    private void failure(JsonNode spec, String path, String method, MvcResult actual, int code, String error) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(code); envelope(actual);
        assertThat(body(actual).get("data").isNull()).isTrue();
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(error);
        assertThat(op(spec, path, method).get("responses").get(Integer.toString(code)).get("x-error-codes"))
                .extracting(JsonNode::asString).contains(error);
    }

    @Test void nineOperationsDocumentAdminBearerStatusesErrorSetsAndRequiredBodies() throws Exception {
        var spec = spec();
        for (var route : ROUTES) {
            var operation = op(spec, route.path(), route.method());
            assertThat(operation.get("security").size()).isEqualTo(1);
            assertThat(operation.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            assertThat(operation.get("tags")).extracting(JsonNode::asString).containsExactly("Admin Advisors");
            assertThat(operation.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2")).containsExactly(route.code());
            assertThat(operation.get("description").asString()).contains("current persisted ACCOUNT", "FORBIDDEN (403)", "No refresh cookie or CSRF", "NOT YET DONE", "Practice is skipped");
            assertThat(operation.get("responses").has("429") || operation.get("responses").has("503")).isFalse();
            if (!route.method().equals("get")) assertThat(operation.get("requestBody").get("required").asBoolean()).isTrue();
            for (String code : operation.get("responses").propertyNames()) assertThat(operation.get("responses").get(code).get("headers").propertyNames())
                    .containsExactlyInAnyOrder("X-Request-ID", "Cache-Control");
        }
        assertThat(op(spec, TEXT, "post").get("responses").get("404").get("x-error-codes")).extracting(JsonNode::asString)
                .containsExactlyInAnyOrder("ADVISOR_NOT_FOUND", "QUESTION_VERSION_NOT_FOUND");
        assertThat(op(spec, TEXT + "/{responseId}/approve", "post").get("responses").get("409").get("x-error-codes"))
                .extracting(JsonNode::asString).containsExactlyInAnyOrder("CONCURRENT_MODIFICATION", "ADVISOR_CONTENT_STATE_CONFLICT");
        assertThat(op(spec, TEXT + "/{responseId}/disable", "post").get("responses").get("409").get("x-error-codes"))
                .extracting(JsonNode::asString).containsExactly("CONCURRENT_MODIFICATION");
    }

    @Test void strictRequestAndRequiredNullableResponseSchemasMatchReviewAndPaginationRules() throws Exception {
        var spec = spec(); var models = schemas(spec);
        for (String name : List.of("AdvisorCreateRequest", "AdvisorEnabledRequest", "AdvisorContentRequest", "AdvisorContentReviewRequest")) {
            var request = models.get(name);
            assertThat(request.get("additionalProperties").asBoolean()).isFalse();
            assertThat(request.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(request.get("properties").propertyNames());
            if (request.get("properties").has("expectedRevision")) {
                var revision = request.get("properties").get("expectedRevision");
                assertThat(revision.get("minimum").asLong()).isZero();
                assertThat(revision.get("format").asString()).isEqualTo("int64"); assertThat(revision.has("default")).isFalse();
            }
        }
        assertThat(models.get("AdvisorCreateRequest").get("properties").get("displayName").get("maxLength").asInt()).isEqualTo(100);
        var request = models.get("AdvisorContentRequest").get("properties");
        assertThat(request.get("contentText").get("maxLength").asInt()).isEqualTo(4000);
        assertThat(request.get("contentText").get("description").asString()).contains("UTF-16", "outer strip", "internal whitespace");
        assertThat(request.get("role").get("enum")).extracting(JsonNode::asString).containsExactly("PHONE_A_FRIEND", "ASK_EXPERTS");
        assertThat(request.get("suggestedOption").get("pattern").asString()).isEqualTo("^[A-D]$");
        for (String field : List.of("approvedByAccountId", "approvedAt")) {
            var output = models.get("AdvisorContentResponse");
            assertThat(output.get("required")).extracting(JsonNode::asString).contains(field);
            assertThat(output.get("properties").get(field).get("anyOf").get(1).get("type").asString()).isEqualTo("null");
        }
        for (String path : List.of(ADVISORS, ADVISORS + "/{advisorId}/responses")) {
            assertThat(parameter(op(spec, path, "get"), "page").get("maximum").asInt()).isEqualTo(10000);
            assertThat(parameter(op(spec, path, "get"), "page").get("default").asInt()).isZero();
            assertThat(parameter(op(spec, path, "get"), "size").get("default").asInt()).isEqualTo(20);
            assertThat(parameter(op(spec, path, "get"), "size").get("maximum").asInt()).isEqualTo(100);
        }
        assertThat(parameter(op(spec, "/api/auth/sessions", "get"), "page").get("maximum").asInt()).isEqualTo(100000);
    }

    @Test void realProfileCreateReadListEnabledAndRevisionNoOpMatchDocumentedShapes() throws Exception {
        var spec = spec(); String auth = bearer(admin()); var created = advisor(auth);
        success(spec, ADVISORS, "post", "AdvisorResponse", 201, created);
        UUID id = UUID.fromString(data(created).get("advisorId").asString());
        assertThat(data(created).get("displayName").asString()).isEqualTo("Example  advisor");
        assertThat(data(created).get("enabled").asBoolean()).isTrue();
        var detail = read(auth, ADVISORS + "/" + id); success(spec, ADVISORS + "/{advisorId}", "get", "AdvisorResponse", 200, detail);
        assertThat(data(detail)).isEqualTo(data(created));
        var list = read(auth, ADVISORS); success(spec, ADVISORS, "get", "PageResponseAdvisorResponse", 200, list);
        assertThat(data(list).get("content").get(0)).isEqualTo(data(created));
        var changed = enabled(auth, id, false, 0); success(spec, ADVISORS + "/{advisorId}/enabled", "put", "AdvisorResponse", 200, changed);
        assertThat(data(changed).get("revision").asLong()).isEqualTo(1);
        var before = snapshot();
        failure(spec, ADVISORS + "/{advisorId}/enabled", "put", enabled(auth, id, false, 0), 409, "CONCURRENT_MODIFICATION");
        var noop = enabled(auth, id, false, 1); success(spec, ADVISORS + "/{advisorId}/enabled", "put", "AdvisorResponse", 200, noop);
        assertThat(data(noop)).isEqualTo(data(changed)); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void historicalDraftCanBeApprovedForDisabledAdvisorAndRetainsApprovalWhenDisabled() throws Exception {
        var spec = spec(); var actor = admin(); String auth = bearer(actor); var created = advisor(auth);
        UUID id = UUID.fromString(data(created).get("advisorId").asString());
        assertThat(enabled(auth, id, false, 0).getResponse().getStatus()).isEqualTo(200);
        var draft = draft(auth, id, "PHONE_A_FRIEND"); success(spec, TEXT, "post", "AdvisorContentResponse", 201, draft);
        assertThat(data(draft).get("questionVersionId").asString()).isEqualTo(historicalVersion.toString());
        assertThat(data(draft).get("contentText").asString()).isEqualTo("Private  advisor text");
        assertThat(data(draft).get("approvedAt").isNull()).isTrue();
        String response = data(draft).get("responseId").asString();
        var approved = send(auth, TEXT + "/" + response + "/approve", Map.of("expectedRevision", 0));
        success(spec, TEXT + "/{responseId}/approve", "post", "AdvisorContentResponse", 200, approved);
        var jwt = decoder.decode(data(actor).get("accessToken").asString());
        assertThat(data(approved).get("approvedByAccountId").asString()).isEqualTo(jwt.getClaimAsString("accountId"));
        var before = snapshot();
        failure(spec, TEXT + "/{responseId}/approve", "post", send(auth, TEXT + "/" + response + "/approve", Map.of("expectedRevision", 0)), 409, "CONCURRENT_MODIFICATION");
        var noop = send(auth, TEXT + "/" + response + "/approve", Map.of("expectedRevision", 1));
        success(spec, TEXT + "/{responseId}/approve", "post", "AdvisorContentResponse", 200, noop);
        assertThat(data(noop)).isEqualTo(data(approved)); assertThat(snapshot()).isEqualTo(before);
        var disabled = send(auth, TEXT + "/" + response + "/disable", Map.of("expectedRevision", 1));
        success(spec, TEXT + "/{responseId}/disable", "post", "AdvisorContentResponse", 200, disabled);
        assertThat(data(disabled).get("status").asString()).isEqualTo("DISABLED");
        assertThat(data(disabled).get("approvedAt")).isEqualTo(data(approved).get("approvedAt"));
        assertThat(data(disabled).get("approvedByAccountId")).isEqualTo(data(approved).get("approvedByAccountId"));
        var detail = read(auth, TEXT + "/" + response); success(spec, TEXT + "/{responseId}", "get", "AdvisorContentResponse", 200, detail);
        assertThat(data(detail)).isEqualTo(data(disabled));
        var list = read(auth, ADVISORS + "/" + id + "/responses");
        success(spec, ADVISORS + "/{advisorId}/responses", "get", "PageResponseAdvisorContentResponse", 200, list);
        assertThat(data(list).get("content").get(0)).isEqualTo(data(disabled));
        failure(spec, TEXT + "/{responseId}/approve", "post", send(auth, TEXT + "/" + response + "/approve", Map.of("expectedRevision", 2)), 409, "ADVISOR_CONTENT_STATE_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets WHERE advisor_response_id=?", Integer.class, UUID.fromString(response))).isZero();
    }

    @Test void disablingNeverApprovedDraftKeepsNullApprovalAndCurrentRevisionRepeatIsNoOp() throws Exception {
        var spec = spec(); String auth = bearer(admin()); UUID advisor = UUID.fromString(data(advisor(auth)).get("advisorId").asString());
        var draft = draft(auth, advisor, "ASK_EXPERTS"); success(spec, TEXT, "post", "AdvisorContentResponse", 201, draft);
        String id = data(draft).get("responseId").asString();
        var disabled = send(auth, TEXT + "/" + id + "/disable", Map.of("expectedRevision", 0));
        success(spec, TEXT + "/{responseId}/disable", "post", "AdvisorContentResponse", 200, disabled);
        assertThat(data(disabled).get("approvedAt").isNull()).isTrue(); assertThat(data(disabled).get("approvedByAccountId").isNull()).isTrue();
        var before = snapshot(); var noop = send(auth, TEXT + "/" + id + "/disable", Map.of("expectedRevision", 1));
        success(spec, TEXT + "/{responseId}/disable", "post", "AdvisorContentResponse", 200, noop);
        assertThat(data(noop)).isEqualTo(data(disabled)); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void missingVersionAndClientReviewMetadataUseDocumentedErrorsWithoutWrites() throws Exception {
        var spec = spec(); String auth = bearer(admin()); UUID id = UUID.fromString(data(advisor(auth)).get("advisorId").asString());
        var before = snapshot();
        failure(spec, TEXT, "post", send(auth, TEXT, Map.of("advisorId", id, "questionVersionId", UUID.randomUUID(), "role", "ASK_EXPERTS",
                "suggestedOption", "B", "contentText", "Synthetic")), 404, "QUESTION_VERSION_NOT_FOUND");
        failure(spec, TEXT, "post", send(auth, TEXT, Map.of("advisorId", id, "questionVersionId", historicalVersion, "role", "ASK_EXPERTS",
                "suggestedOption", "B", "contentText", "Synthetic", "status", "APPROVED")), 400, "INVALID_REQUEST");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void revokedAdminFamilyCannotReadOrCreateDespiteValidAdminJwt() throws Exception {
        var spec = spec(); var actor = admin(); String auth = bearer(actor); UUID id = UUID.fromString(data(advisor(auth)).get("advisorId").asString());
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", UUID.fromString(data(actor).get("authSessionId").asString()));
        var before = snapshot(); clearInvocations(redis);
        failure(spec, ADVISORS + "/{advisorId}", "get", read(auth, ADVISORS + "/" + id), 403, "FORBIDDEN");
        failure(spec, TEXT, "post", draft(auth, id, "PHONE_A_FRIEND"), 403, "FORBIDDEN");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    @Test void documentationFetchDoesNotWriteCallRedisOrExposeLiveContentAndAllRefsResolve() throws Exception {
        var actor = admin(); String auth = bearer(actor); UUID id = UUID.fromString(data(advisor(auth)).get("advisorId").asString());
        assertThat(draft(auth, id, "PHONE_A_FRIEND").getResponse().getStatus()).isEqualTo(201);
        var before = snapshot(); clearInvocations(redis); var spec = spec();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        assertThat(spec.toString()).doesNotContain("Private  advisor text", "Private advisor fixture", "Private advisor explanation", PASSWORD,
                data(actor).get("accessToken").asString(), actor.getResponse().getCookie(cookies.refreshName()).getValue());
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
