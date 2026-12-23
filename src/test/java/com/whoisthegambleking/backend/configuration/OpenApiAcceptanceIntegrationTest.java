package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import org.springframework.core.ResolvableType;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Final served-contract/MVC/export boundary; existing domain suites verify representative real HTTP payloads. */
class OpenApiAcceptanceIntegrationTest extends AuthenticationHttpSupport {
    private static final Set<String> METHODS = Set.of("get", "post", "put", "patch", "delete", "head", "options", "trace");
    @Autowired private RequestMappingHandlerMapping mappings;
    @Autowired private BuildProperties build;

    private JsonNode served() throws Exception {
        return body(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn());
    }
    private Map<String, JsonNode> operations(JsonNode spec) {
        var result = new TreeMap<String, JsonNode>();
        for (String path : spec.get("paths").propertyNames()) for (String method : spec.get("paths").get(path).propertyNames()) {
            assertThat(METHODS).contains(method);
            assertThat(result.put(method.toUpperCase(java.util.Locale.ROOT) + " " + path, spec.get("paths").get(path).get(method))).isNull();
        }
        return result;
    }

    @Test void everyExplicitMvcOperationMatchesTheFrozenContractWithoutInventedOrHiddenRoutes() throws Exception {
        var spec = served(); var operations = operations(spec); var runtime = new HashSet<String>(); var controllers = new HashSet<Class<?>>();
        for (var entry : mappings.getHandlerMethods().entrySet()) {
            Class<?> type = entry.getValue().getBeanType();
            if (!type.getPackageName().equals("com.whoisthegambleking.backend.controller")) continue;
            controllers.add(type);
            assertHttpContractType(ResolvableType.forMethodReturnType(entry.getValue().getMethod()));
            assertThat(entry.getKey().getMethodsCondition().getMethods()).isNotEmpty();
            for (RequestMethod method : entry.getKey().getMethodsCondition().getMethods()) for (String path : entry.getKey().getPatternValues()) {
                assertThat(runtime.add(method.name() + " " + path)).as(method + " " + path).isTrue();
            }
        }
        assertThat(controllers).hasSize(28); assertThat(runtime).hasSize(84).containsExactlyInAnyOrderElementsOf(operations.keySet());
        var identities = new TreeSet<String>(); var ids = new HashSet<String>(); var declaredTags = new HashSet<String>();
        for (var tag : spec.get("tags")) declaredTags.add(tag.get("name").asString());
        operations.forEach((route, operation) -> {
            assertThat(ids.add(operation.get("operationId").asString())).isTrue(); identities.add(route + " " + operation.get("operationId").asString());
            assertThat(operation.get("summary").asString()).isNotBlank(); assertThat(operation.get("description").asString()).isNotBlank();
            assertThat(operation.get("tags").size()).isEqualTo(1); assertThat(declaredTags).contains(operation.get("tags").get(0).asString());
            var actualPathParameters = new HashSet<String>();
            for (var parameter : operation.path("parameters")) {
                if (parameter.get("in").asString().equals("path")) {
                    actualPathParameters.add(parameter.get("name").asString()); assertThat(parameter.get("required").asBoolean()).isTrue();
                }
                assertThat(parameter.get("name").asString()).isNotIn("principal", "authentication", "actor", "request", "response");
            }
            var expectedPathParameters = new HashSet<String>(); var matcher = java.util.regex.Pattern.compile("\\{([^}]+)}").matcher(route);
            while (matcher.find()) expectedPathParameters.add(matcher.group(1));
            assertThat(actualPathParameters).as(route).isEqualTo(expectedPathParameters);
        });
        assertThat(identities).containsExactlyInAnyOrderElementsOf(FROZEN_OPERATIONS.lines().filter(line -> !line.isBlank()).toList());
        assertThat(spec.get("paths").propertyNames()).allMatch(path -> path.startsWith("/api/"));
        assertThat(spec.toString()).doesNotContain("PlayerPrincipal", "HttpServletRequest", "HttpServletResponse", "JpaRepository");
        var schemas = spec.get("components").get("schemas");
        assertThat(schemas.propertyNames()).doesNotContain("Authentication", "CsrfToken", "Pageable", "Sort");
    }

    @Test void everyOperationHasTheExactApprovedAuthenticationConjunctionAndRoleProse() throws Exception {
        var spec = served(); assertThat(spec.path("security").isMissingNode() || spec.path("security").isEmpty()).isTrue();
        operations(spec).forEach((route, operation) -> {
            String method = route.substring(0, route.indexOf(' ')); String path = route.substring(route.indexOf(' ') + 1);
            var required = new TreeSet<String>();
            if (!path.startsWith("/api/auth/")) {
                if (!path.equals("/api/question-categories")) required.add("bearerAuth");
            } else {
                if (!method.equals("GET")) required.addAll(Set.of("csrfHeader", "csrfCookie"));
                if (path.startsWith("/api/auth/upgrade") || path.startsWith("/api/auth/sessions")
                        || path.equals("/api/auth/logout") || path.equals("/api/auth/logout-all") || path.equals("/api/auth/password/change")) required.add("bearerAuth");
                if ((path.startsWith("/api/auth/register") || path.startsWith("/api/auth/upgrade"))
                        && (method.equals("GET") || path.endsWith("/verify") || path.endsWith("/resend"))) required.add("signupCookie");
                if (path.equals("/api/auth/refresh")) required.add("refreshCookie");
            }
            var security = operation.get("security");
            if (required.isEmpty()) assertThat(security).as(route).isEmpty();
            else {
                assertThat(security.size()).as(route).isEqualTo(1);
                assertThat(security.get(0).propertyNames()).as(route).containsExactlyInAnyOrderElementsOf(required);
                for (var scopes : security.get(0)) assertThat(scopes).isEmpty();
            }
            if (path.startsWith("/api/admin/")) assertThat(operation.get("description").asString()).as(route).contains("ADMIN");
        });
        var schemes = spec.get("components").get("securitySchemes");
        assertThat(schemes.propertyNames()).containsExactlyInAnyOrder("bearerAuth", "csrfHeader", "csrfCookie", "refreshCookie", "signupCookie");
    }

    @Test void concreteEnvelopesErrorsHeadersAndAllReferencesStayValidAcrossAllGroups() throws Exception {
        var spec = served(); refs(spec, spec); var schemas = spec.get("components").get("schemas");
        operations(spec).forEach((route, operation) -> {
            assertThat(operation.get("responses").size()).isPositive();
            for (String status : operation.get("responses").propertyNames()) {
                var response = operation.get("responses").get(status);
                assertThat(response.get("headers").has("X-Request-ID")).as(route + " " + status).isTrue();
                var schema = response.get("content").get("application/json").get("schema");
                assertThat(schema.get("$ref").asString()).startsWith("#/components/schemas/Api");
                var model = spec.at(schema.get("$ref").asString().substring(1));
                assertThat(model.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("data", "error", "traceId");
                if (Integer.parseInt(status) >= 400) {
                    assertThat(response.get("x-error-codes")).isNotEmpty();
                    for (var code : response.get("x-error-codes")) assertThat(ErrorCode.valueOf(code.asString()).getStatus().value()).as(route + " " + code).isEqualTo(Integer.parseInt(status));
                }
            }
        });
        for (String name : schemas.propertyNames()) {
            var schema = schemas.get(name);
            if (name.startsWith("ApiResponse")) {
                var data = schema.get("properties").get("data");
                if (name.equals("ApiResponseVoid")) assertThat(data.get("type").asString()).isEqualTo("null");
                else assertThat(data.get("anyOf").get(1).get("type").asString()).isEqualTo("null");
            }
        }
        var importFailure = spec.get("paths").get("/api/admin/questions/import").get("post").get("responses").get("422");
        assertThat(importFailure.get("content").get("application/json").get("schema").get("$ref").asString()).isEqualTo("#/components/schemas/ApiResponseImportReport");
    }

    @Test void exportIsCanonicalHostNeutralAndMatchesServedJsonWithoutResolvingLiveStateOrSecrets() throws Exception {
        var actor = guest(); var specBefore = served(); var before = snapshot(); clearInvocations(redis);
        var actual = mvc.perform(get("/v3/api-docs").header("Host", "untrusted.example.invalid")
                .header("X-Forwarded-Host", "forwarded.example.invalid")).andExpect(status().isOk()).andReturn();
        var spec = body(actual); assertThat(spec).isEqualTo(specBefore);
        assertThat(spec.get("openapi").asString()).isEqualTo("3.1.0");
        assertThat(spec.get("info").get("version").asString()).isEqualTo(build.getVersion());
        assertThat(spec.get("servers").size()).isEqualTo(1); assertThat(spec.get("servers").get(0).get("url").asString()).isEqualTo("/");
        assertThat(actual.getResponse().getCookies()).isEmpty(); assertThat(actual.getRequest().getSession(false)).isNull();
        String exported = json.writerWithDefaultPrettyPrinter().writeValueAsString(sorted(spec)) + "\n";
        String repeated = json.writerWithDefaultPrettyPrinter().writeValueAsString(sorted(served())) + "\n"; assertThat(repeated).isEqualTo(exported);
        assertThat(exported).doesNotContain("untrusted.example.invalid", "forwarded.example.invalid", "subsequent API groups", "Final frontend acceptance/export is NOT YET DONE",
                PASSWORD, data(actor).get("accessToken").asString(), actor.getResponse().getCookie(cookies.refreshName()).getValue());
        assertThat(json.readTree(exported)).isEqualTo(spec);
        Files.writeString(Path.of("target/openapi.json"), exported, StandardCharsets.UTF_8);
        assertThat(json.readTree(Files.readString(Path.of("target/openapi.json"), StandardCharsets.UTF_8))).isEqualTo(spec);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
    }

    private void assertHttpContractType(ResolvableType type) {
        Class<?> raw = type.resolve();
        if (raw == null) return;
        // Entity and DTO simple names can legitimately coincide (for example AdvisorResponse).
        assertThat(raw.isAnnotationPresent(jakarta.persistence.Entity.class)).as(type.toString()).isFalse();
        assertThat(raw.getPackageName()).doesNotStartWith("com.whoisthegambleking.backend.repository");
        for (var generic : type.getGenerics()) assertHttpContractType(generic);
        if (raw.isRecord() && raw.getPackageName().startsWith("com.whoisthegambleking.backend.dto")) {
            for (var component : raw.getRecordComponents()) assertHttpContractType(ResolvableType.forType(component.getGenericType()));
        }
    }

    private JsonNode sorted(JsonNode value) {
        if (value.isObject()) {
            var object = json.createObjectNode();
            for (String key : new TreeSet<>(value.propertyNames())) object.set(key, sorted(value.get(key)));
            return object;
        }
        if (value.isArray()) {
            var array = json.createArrayNode(); for (var child : value) array.add(sorted(child)); return array;
        }
        return value;
    }
    private void refs(JsonNode root, JsonNode node) {
        if (node.isObject() && node.has("$ref")) {
            String ref = node.get("$ref").asString(); assertThat(ref).startsWith("#/"); assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
        }
        if (node.isContainer()) for (var child : node) refs(root, child);
    }

    // Stable public operationIds are intentional contract data, independent of future Java method/class renaming.
    private static final String FROZEN_OPERATIONS = """
            GET /api/admin/advisor-responses/{responseId} adminAdvisorContent_get
            GET /api/admin/advisors adminAdvisor_list
            GET /api/admin/advisors/{advisorId} adminAdvisor_get
            GET /api/admin/advisors/{advisorId}/responses adminAdvisor_responses
            GET /api/admin/audio/assets adminAudio_list
            GET /api/admin/audio/assets/{assetId} adminAudio_get
            GET /api/admin/audio/publications/{responseId} adminAudioReview_current
            GET /api/admin/audio/review-queue adminAudioReview_queue
            GET /api/admin/audio/upload-policy adminAudio_policy
            GET /api/admin/game-rules adminGameRule_list
            GET /api/admin/game-rules/activations/{mode} adminGameRule_activation
            GET /api/admin/game-rules/{ruleSetId} adminGameRule_get
            GET /api/admin/question-reports adminQuestionReport_list
            GET /api/admin/question-reports/{reportId} adminQuestionReport_get
            GET /api/admin/questions adminQuestion_search
            GET /api/admin/questions/{sourceId} adminQuestion_get
            GET /api/admin/questions/{sourceId}/versions adminQuestion_versions
            GET /api/admin/statistics adminStatistics_get
            GET /api/auth/csrf csrf_csrf
            GET /api/auth/register registration_resume
            GET /api/auth/sessions sessionManagement_list
            GET /api/auth/upgrade guestUpgrade_resume
            GET /api/game-rules/current playerGameRule_currentRules
            GET /api/game-sessions/history gameHistory_list
            GET /api/game-sessions/{sessionId}/answers/{questionNumber} gameSession_answerResult
            GET /api/game-sessions/{sessionId}/current-question gameSession_currentQuestion
            GET /api/game-sessions/{sessionId}/lifelines playerGameRule_lifelines
            GET /api/game-sessions/{sessionId}/lifelines/ask-experts/audio/{questionNumber}/{position} expertPanel_audio
            GET /api/game-sessions/{sessionId}/lifelines/phone-a-friend/audio/{questionNumber} phoneFriend_audio
            GET /api/game-sessions/{sessionId}/result gameSession_result
            GET /api/game-sessions/{sessionId}/rules playerGameRule_sessionRules
            GET /api/leaderboard leaderboard_list
            GET /api/players/me playerProfile_get
            GET /api/players/me/achievements playerAchievement_summary
            GET /api/players/me/avatar-options playerProfile_avatarOptions
            GET /api/players/me/question-reports questionReport_list
            GET /api/players/me/question-reports/{reportId} questionReport_get
            GET /api/question-categories questionCategory_categories
            PATCH /api/admin/accounts/{accountId}/status accountAdministration_changeStatus
            PATCH /api/admin/question-reports/{reportId}/review adminQuestionReport_review
            PATCH /api/admin/questions/{sourceId}/status adminQuestion_status
            PATCH /api/players/me playerProfile_update
            POST /api/admin/advisor-responses adminAdvisorContent_create
            POST /api/admin/advisor-responses/{responseId}/approve adminAdvisorContent_approve
            POST /api/admin/advisor-responses/{responseId}/disable adminAdvisorContent_disable
            POST /api/admin/advisors adminAdvisor_create
            POST /api/admin/audio/assets/{assetId}/approve adminAudioReview_approve
            POST /api/admin/audio/assets/{assetId}/disable adminAudioReview_disable
            POST /api/admin/audio/assets/{assetId}/preview adminAudio_preview
            POST /api/admin/audio/upload-tickets adminAudio_initiate
            POST /api/admin/audio/upload-tickets/{ticketId}/cleanup adminAudio_cleanup
            POST /api/admin/audio/upload-tickets/{ticketId}/finalize adminAudio_finalizeUpload
            POST /api/admin/game-rules adminGameRule_create
            POST /api/admin/questions/import adminQuestion_importQuestions
            POST /api/auth/guest guest_create
            POST /api/auth/login login_login
            POST /api/auth/logout sessionManagement_logout
            POST /api/auth/logout-all sessionManagement_logoutAll
            POST /api/auth/password/change passwordChange_change
            POST /api/auth/password/forgot passwordRecovery_forgot
            POST /api/auth/password/reset passwordRecovery_reset
            POST /api/auth/refresh refresh_refresh
            POST /api/auth/register registration_register
            POST /api/auth/register/resend registration_resend
            POST /api/auth/register/verify registration_verify
            POST /api/auth/sessions/{sessionId}/revoke sessionManagement_revoke
            POST /api/auth/upgrade guestUpgrade_upgrade
            POST /api/auth/upgrade/resend guestUpgrade_resend
            POST /api/auth/upgrade/verify guestUpgrade_verify
            POST /api/game-sessions gameSession_create
            POST /api/game-sessions/{sessionId}/abandon gameSession_abandon
            POST /api/game-sessions/{sessionId}/answers gameSession_answer
            POST /api/game-sessions/{sessionId}/lifelines/ask-audience gameSession_askAudience
            POST /api/game-sessions/{sessionId}/lifelines/ask-experts expertPanel_use
            POST /api/game-sessions/{sessionId}/lifelines/fifty-fifty gameSession_fiftyFifty
            POST /api/game-sessions/{sessionId}/lifelines/phone-a-friend phoneFriend_use
            POST /api/game-sessions/{sessionId}/open-question gameSession_openQuestion
            POST /api/game-sessions/{sessionId}/question-reports questionReport_submit
            POST /api/game-sessions/{sessionId}/start-answering gameSession_startAnswering
            POST /api/game-sessions/{sessionId}/stop gameSession_stop
            PUT /api/admin/advisors/{advisorId}/enabled adminAdvisor_changeEnabled
            PUT /api/admin/audio/upload-policy adminAudio_changePolicy
            PUT /api/admin/game-rules/activations/{mode} adminGameRule_activate
            PUT /api/admin/questions/{sourceId} adminQuestion_update
            """;
}
