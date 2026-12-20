package com.whoisthegambleking.backend.controller;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed JWT -> controller -> real service -> H2; branch/locking evidence remains in F29.2–F29.4. */
class AdvisorContentAccessIntegrationTest extends AuthenticationHttpSupport {
    private static final String ADVISORS = "/api/admin/advisors";
    private static final String CONTENT = "/api/admin/advisor-responses";
    private static final Set<String> ADVISOR_FIELDS = Set.of("advisorId", "displayName", "enabled", "createdAt", "updatedAt", "revision");
    private static final Set<String> CONTENT_FIELDS = Set.of("responseId", "advisorId", "questionVersionId", "role", "suggestedOption",
            "contentText", "status", "approvedByAccountId", "approvedAt", "createdAt", "updatedAt", "revision");
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private RequestMappingHandlerMapping mappings;
    private Long categoryId;
    private Long subcategoryId;
    private Long questionId;
    private UUID oldVersionId;
    private UUID currentVersionId;
    private UUID advisorId;
    private UUID responseId;
    private final List<UUID> advisorIds = new ArrayList<>();

    @BeforeEach
    void committedCatalog() {
        tx().executeWithoutResult(status -> {
            var category = new Category("F29_5_HTTP");
            entities.persist(category); categoryId = category.getId();
            var subcategory = new Subcategory(category, "SUBCATEGORY");
            entities.persist(subcategory); subcategoryId = subcategory.getId();
            var question = new Question("F29_5_HTTP", NOW);
            entities.persist(question); questionId = question.getId();
            var data = new QuestionImportRequest("F29_5_HTTP", 1, 1, "CATEGORY", "SUBCATEGORY", "VN",
                    "Saved wording", Map.of("A", "First", "B", "Second", "C", "Third", "D", "Fourth"),
                    "A", "Explanation", "f29_5_http");
            var old = new QuestionVersion(question, category, subcategory, data, "a".repeat(64), NOW);
            entities.persist(old); oldVersionId = old.getId();
            question.nextVersion(NOW.plusSeconds(1));
            var current = new QuestionVersion(question, category, subcategory, data, "b".repeat(64), NOW.plusSeconds(1));
            entities.persist(current); currentVersionId = current.getId();
            var advisor = new Advisor("Content character", NOW);
            entities.persist(advisor); advisorId = advisor.getId(); advisorIds.add(advisorId);
            var response = new AdvisorResponse(advisor, old, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Saved draft advice B", NOW);
            entities.persist(response); responseId = response.getId();
        });
    }



    @AfterEach
    void removeOnlyOwnedFixtures() {
        for (UUID id : advisorIds) {
            jdbc.update("DELETE FROM advisor_responses WHERE advisor_id=?", id);
            jdbc.update("DELETE FROM advisors WHERE id=?", id);
        }
        if (questionId != null) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", questionId);
            jdbc.update("DELETE FROM questions WHERE id=?", questionId);
        }
        if (subcategoryId != null) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategoryId);
        if (categoryId != null) jdbc.update("DELETE FROM categories WHERE id=?", categoryId);
    }

    private MvcResult admin() throws Exception {
        bootstrap.bootstrap("advisor-http@example.test", PASSWORD, "Administrator");
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of(
                "email", "advisor-http@example.test", "password", PASSWORD)))).andExpect(status().isOk()).andReturn();
    }

    private String draftBody() throws Exception {
        return json.writeValueAsString(Map.of("advisorId", advisorId, "questionVersionId", oldVersionId,
                "role", "PHONE_A_FRIEND", "suggestedOption", "B", "contentText", "  Historical advice B  "));
    }

    private List<MockHttpServletRequestBuilder> routes() throws Exception {
        return List.of(post(ADVISORS).content("{\"displayName\":\"New character\"}"), get(ADVISORS), get(ADVISORS + "/" + advisorId),
                put(ADVISORS + "/" + advisorId + "/enabled").content("{\"enabled\":false,\"expectedRevision\":0}"),
                get(ADVISORS + "/" + advisorId + "/responses"), post(CONTENT).content(draftBody()), get(CONTENT + "/" + responseId),
                post(CONTENT + "/" + responseId + "/approve").content("{\"expectedRevision\":0}"),
                post(CONTENT + "/" + responseId + "/disable").content("{\"expectedRevision\":0}"));
    }

    @Test
    void adminCanCreateReadListAndReviewExactHistoricalContentThroughSafeHttpDtos() throws Exception {
        var actor = admin(); String token = bearer(actor);
        var character = mvc.perform(post(ADVISORS).header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"  HTTP character  \"}")).andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store"))).andReturn();
        UUID createdId = UUID.fromString(data(character).get("advisorId").asString()); advisorIds.add(createdId);
        assertFields(data(character), ADVISOR_FIELDS);
        assertThat(data(character).get("displayName").asString()).isEqualTo("HTTP character");
        assertThat(data(character).get("enabled").asBoolean()).isTrue();
        var read = mvc.perform(get(ADVISORS + "/" + createdId).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(read)).isEqualTo(data(character));
        var disabled = mvc.perform(put(ADVISORS + "/" + createdId + "/enabled").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"expectedRevision\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.revision").value(1)).andReturn();
        assertFields(data(disabled), ADVISOR_FIELDS);
        var expected = jdbc.queryForList("SELECT id FROM advisors ORDER BY created_at DESC,id DESC", UUID.class);
        var listing = mvc.perform(get(ADVISORS).queryParam("size", "1").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2)).andReturn();
        assertThat(data(listing).get("content").get(0).get("advisorId").asString()).isEqualTo(expected.getFirst().toString());
        mvc.perform(get(ADVISORS).queryParam("page", "1").queryParam("size", "1").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].advisorId").value(expected.get(1).toString()));
        assertFields(data(listing).get("content").get(0), ADVISOR_FIELDS);
        var draft = mvc.perform(post(CONTENT).header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON).content(draftBody()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store"))).andReturn();
        assertFields(data(draft), CONTENT_FIELDS);
        String id = data(draft).get("responseId").asString();
        assertThat(data(draft).get("questionVersionId").asString()).isEqualTo(oldVersionId.toString());
        assertThat(data(draft).get("suggestedOption").asString()).isEqualTo("B");
        assertThat(data(draft).get("contentText").asString()).isEqualTo("Historical advice B");
        assertThat(data(draft).get("approvedAt").isNull()).isTrue();
        var approved = mvc.perform(post(CONTENT + "/" + id + "/approve").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":0}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.revision").value(1)).andReturn();
        assertFields(data(approved), CONTENT_FIELDS);
        assertThat(data(approved).get("approvedByAccountId").asString())
                .isEqualTo(decoder.decode(data(actor).get("accessToken").asString()).getClaimAsString("accountId"));
        var reload = mvc.perform(get(CONTENT + "/" + id).header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isOk()).andReturn();
        assertThat(data(reload)).isEqualTo(data(approved));
        var contentList = mvc.perform(get(ADVISORS + "/" + advisorId + "/responses").queryParam("size", "1")
                .header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2)).andReturn();
        assertFields(data(contentList).get("content").get(0), CONTENT_FIELDS);
        var retired = mvc.perform(post(CONTENT + "/" + id + "/disable").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DISABLED"))
                .andExpect(jsonPath("$.data.revision").value(2)).andReturn();
        assertThat(data(retired).get("approvedAt")).isEqualTo(data(approved).get("approvedAt"));
        assertThat(data(retired).get("contentText")).isEqualTo(data(approved).get("contentText"));
        assertThat(body(retired).get("error").isNull()).isTrue();
        assertThat(body(retired).get("traceId").asString()).isEqualTo(retired.getResponse().getHeader("X-Request-ID"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action LIKE 'ADVISOR_CONTENT_%'", Integer.class)).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"anonymous", "player", "guest", "invalid-token"})
    void everyNewRouteRejectsUnprivilegedOrInvalidBearerWithoutContentOrWrites(String kind) throws Exception {
        String token = switch (kind) {
            case "player" -> bearer(register()); case "guest" -> bearer(guest());
            case "invalid-token" -> "Bearer invalid.jwt.signature"; default -> null;
        };
        var before = snapshot();
        for (var route : routes()) {
            if (token != null) route.header(HttpHeaders.AUTHORIZATION, token);
            var response = mvc.perform(route.contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().is(kind.equals("anonymous") || kind.equals("invalid-token") ? 401 : 403)).andReturn();
            assertThat(body(response).get("data").isNull()).isTrue();
            assertThat(response.getResponse().getContentAsString()).doesNotContain("Saved draft advice B", "Historical advice B");
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"locked", "demoted", "revoked", "expired-family"})
    void oldAdminJwtCannotBypassCurrentPersistedEligibilityOnAnyRoute(String kind) throws Exception {
        var actor = admin();
        var jwt = decoder.decode(data(actor).get("accessToken").asString());
        switch (kind) {
            case "locked" -> jdbc.update("UPDATE accounts SET status='LOCKED' WHERE email='advisor-http@example.test'");
            case "demoted" -> jdbc.update("UPDATE accounts SET role='PLAYER' WHERE email='advisor-http@example.test'");
            case "revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?", UUID.fromString(jwt.getClaimAsString("authSessionId")));
            case "expired-family" -> jdbc.update("UPDATE auth_sessions SET created_at=?,expires_at=? WHERE id=?",
                    OffsetDateTime.ofInstant(NOW.minusSeconds(1), ZoneOffset.UTC), OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC),
                    UUID.fromString(jwt.getClaimAsString("authSessionId")));
            default -> throw new AssertionError(kind);
        }
        var before = snapshot();
        for (var route : routes()) mvc.perform(route.header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("FORBIDDEN"))
                .andExpect(jsonPath("$.data").isEmpty());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void refreshCookieAloneCannotAuthenticateAnyAdvisorOrContentRoute() throws Exception {
        var actor = admin(); var before = snapshot();
        for (var route : routes()) mvc.perform(route.cookie(actor.getResponse().getCookie(cookies.refreshName()))
                .contentType(MediaType.APPLICATION_JSON)).andExpect(status().isUnauthorized());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void onlyAdminRoutesAreRegisteredAndContentHasNoEditOrDeleteEndpoint() throws Exception {
        var actor = admin(); var before = snapshot();
        var paths = mappings.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType() == AdminAdvisorController.class
                        || entry.getValue().getBeanType() == AdminAdvisorContentController.class)
                .flatMap(entry -> entry.getKey().getPatternValues().stream()).toList();
        assertThat(paths).isNotEmpty().allMatch(path -> path.startsWith("/api/admin/"));
        for (var method : List.of(HttpMethod.PUT, HttpMethod.DELETE)) {
            mvc.perform(request(method, CONTENT + "/" + responseId).header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                    .andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.error.errorCode").value("METHOD_NOT_ALLOWED"));
        }
        assertThat(snapshot()).isEqualTo(before);
    }


    @ParameterizedTest
    @ValueSource(strings = {"name-number", "name-duplicate", "name-trailing", "enabled-string", "enabled-number", "enabled-empty",
            "revision-string", "revision-fraction", "review-unknown", "review-duplicate", "content-status", "content-reviewer",
            "role-number", "option-number", "text-boolean", "uuid-invalid"})
    void strictJsonRejectsAmbiguousTypesAndClientControlledReviewMetadata(String kind) throws Exception {
        var actor = admin(); var before = snapshot();
        MockHttpServletRequestBuilder route;
        String input;
        switch (kind) {
            case "name-number" -> { route = post(ADVISORS); input = "{\"displayName\":42}"; }
            case "name-duplicate" -> { route = post(ADVISORS); input = "{\"displayName\":\"A\",\"displayName\":\"B\"}"; }
            case "name-trailing" -> { route = post(ADVISORS); input = "{\"displayName\":\"A\"}{}"; }
            case "enabled-string", "enabled-number", "enabled-empty" -> {
                route = put(ADVISORS + "/" + advisorId + "/enabled");
                String value = kind.equals("enabled-number") ? "1" : kind.equals("enabled-empty") ? "\"\"" : "\"false\"";
                input = "{\"enabled\":" + value + ",\"expectedRevision\":0}";
            }
            case "revision-string", "revision-fraction", "review-unknown", "review-duplicate" -> {
                route = post(CONTENT + "/" + responseId + "/approve");
                input = switch (kind) {
                    case "revision-string" -> "{\"expectedRevision\":\"0\"}";
                    case "revision-fraction" -> "{\"expectedRevision\":0.5}";
                    case "review-unknown" -> "{\"expectedRevision\":0,\"approvedAt\":\"2026-12-07T04:00:00Z\"}";
                    default -> "{\"expectedRevision\":0,\"expectedRevision\":1}";
                };
            }
            default -> {
                route = post(CONTENT); input = draftBody();
                input = switch (kind) {
                    case "content-status" -> input.substring(0, input.length() - 1) + ",\"status\":\"APPROVED\"}";
                    case "content-reviewer" -> input.substring(0, input.length() - 1) + ",\"approvedByAccountId\":\"" + advisorId + "\"}";
                    case "role-number" -> input.replace("\"PHONE_A_FRIEND\"", "0");
                    case "option-number" -> input.replace("\"suggestedOption\":\"B\"", "\"suggestedOption\":1");
                    case "text-boolean" -> input.replace("\"contentText\":\"  Historical advice B  \"", "\"contentText\":true");
                    case "uuid-invalid" -> input.replace(oldVersionId.toString(), "bad-id");
                    default -> throw new AssertionError(kind);
                };
            }
        }
        mvc.perform(route.header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("INVALID_REQUEST"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"name-blank", "name-long", "enabled-null", "review-missing", "review-null", "review-negative",
            "content-null-version", "content-null-role", "option-invalid", "text-long"})
    void requiredAndBoundedHttpFieldsReturnValidationDetailsWithoutWrites(String kind) throws Exception {
        var actor = admin(); var before = snapshot();
        MockHttpServletRequestBuilder route; String input; String field;
        switch (kind) {
            case "name-blank", "name-long" -> {
                route = post(ADVISORS); field = "displayName";
                input = json.writeValueAsString(Map.of("displayName", kind.equals("name-long") ? "x".repeat(101) : "  "));
            }
            case "enabled-null" -> { route = put(ADVISORS + "/" + advisorId + "/enabled"); field = "enabled"; input = "{\"enabled\":null,\"expectedRevision\":0}"; }
            case "review-missing", "review-null", "review-negative" -> {
                route = post(CONTENT + "/" + responseId + "/disable"); field = "expectedRevision";
                input = kind.equals("review-missing") ? "{}" : kind.equals("review-null") ? "{\"expectedRevision\":null}" : "{\"expectedRevision\":-1}";
            }
            default -> {
                route = post(CONTENT); input = draftBody();
                field = switch (kind) {
                    case "content-null-version" -> "questionVersionId"; case "content-null-role" -> "role";
                    case "option-invalid" -> "suggestedOption"; default -> "contentText";
                };
                input = switch (kind) {
                    case "content-null-version" -> input.replace("\"" + oldVersionId + "\"", "null");
                    case "content-null-role" -> input.replace("\"PHONE_A_FRIEND\"", "null");
                    case "option-invalid" -> input.replace("\"suggestedOption\":\"B\"", "\"suggestedOption\":\"E\"");
                    case "text-long" -> input.replace("  Historical advice B  ", "x".repeat(4001));
                    default -> throw new AssertionError(kind);
                };
            }
        }
        mvc.perform(route.header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.details[0].field").value(field));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void unknownAdvisorContentAndVersionReturnDistinctNotFoundErrors() throws Exception {
        var actor = admin(); var before = snapshot(); UUID missing = UuidCreator.getTimeOrderedEpoch(NOW);
        for (var route : List.of(get(ADVISORS + "/" + missing), get(ADVISORS + "/" + missing + "/responses"),
                put(ADVISORS + "/" + missing + "/enabled").content("{\"enabled\":false,\"expectedRevision\":0}"))) {
            mvc.perform(route.header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.errorCode").value("ADVISOR_NOT_FOUND"));
        }
        for (var route : List.of(get(CONTENT + "/" + missing), post(CONTENT + "/" + missing + "/approve").content("{\"expectedRevision\":0}"),
                post(CONTENT + "/" + missing + "/disable").content("{\"expectedRevision\":0}"))) {
            mvc.perform(route.header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.errorCode").value("ADVISOR_CONTENT_NOT_FOUND"));
        }
        mvc.perform(post(CONTENT).header(HttpHeaders.AUTHORIZATION, bearer(actor)).contentType(MediaType.APPLICATION_JSON)
                .content(draftBody().replace(oldVersionId.toString(), missing.toString())))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.errorCode").value("QUESTION_VERSION_NOT_FOUND"));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void staleRevisionsAndDisabledApprovalReturn409WhileCurrentRevisionNoOpsPreserveAudit() throws Exception {
        var actor = admin(); String token = bearer(actor);
        mvc.perform(put(ADVISORS + "/" + advisorId + "/enabled").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"expectedRevision\":0}"))
                .andExpect(status().isOk());
        mvc.perform(post(CONTENT + "/" + responseId + "/approve").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":0}"))
                .andExpect(status().isOk());
        var before = snapshot();
        mvc.perform(put(ADVISORS + "/" + advisorId + "/enabled").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"expectedRevision\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("CONCURRENT_MODIFICATION"));
        for (var action : List.of("approve", "disable")) mvc.perform(post(CONTENT + "/" + responseId + "/" + action)
                .header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("CONCURRENT_MODIFICATION"));
        mvc.perform(post(CONTENT + "/" + responseId + "/approve").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        assertThat(snapshot()).isEqualTo(before);
        mvc.perform(post(CONTENT + "/" + responseId + "/disable").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":1}"))
                .andExpect(status().isOk());
        var disabled = snapshot();
        mvc.perform(post(CONTENT + "/" + responseId + "/approve").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":2}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.errorCode").value("ADVISOR_CONTENT_STATE_CONFLICT"));
        assertThat(snapshot()).isEqualTo(disabled);
    }

    @ParameterizedTest
    @ValueSource(strings = {"advisor-size", "content-page", "uuid", "content-type"})
    void invalidPaginationTypedPathsAndMediaTypeFailSafely(String kind) throws Exception {
        var actor = admin(); var before = snapshot();
        var route = switch (kind) {
            case "advisor-size" -> get(ADVISORS).queryParam("size", "101");
            case "content-page" -> get(ADVISORS + "/" + advisorId + "/responses").queryParam("page", "10001");
            case "uuid" -> get(CONTENT + "/not-a-uuid");
            case "content-type" -> post(ADVISORS).contentType(MediaType.TEXT_PLAIN).content("Character");
            default -> throw new AssertionError(kind);
        };
        mvc.perform(route.header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().is(kind.equals("content-type") ? 415 : 400));
        assertThat(snapshot()).isEqualTo(before);
    }

    private void assertFields(JsonNode node, Set<String> expected) {
        var actual = new java.util.HashSet<String>();
        node.properties().forEach(entry -> actual.add(entry.getKey()));
        assertThat(actual).isEqualTo(expected);
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }
}
