package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.support.AudioFlowSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generated contracts versus HTTP/DB; detailed storage, concurrency and policy branches remain in existing suites. */
class OpenApiAudioAdministrationIntegrationTest extends AudioFlowSupport {
    private static final String API = "/api/admin/audio";
    private record Route(String path, String method, boolean replay) {}
    private static final List<Route> ROUTES = List.of(
            new Route("/upload-tickets", "post", true), new Route("/upload-tickets/{ticketId}/finalize", "post", true),
            new Route("/assets/{assetId}", "get", false), new Route("/assets", "get", false),
            new Route("/assets/{assetId}/preview", "post", false), new Route("/upload-policy", "get", false),
            new Route("/upload-policy", "put", false), new Route("/upload-tickets/{ticketId}/cleanup", "post", false),
            new Route("/assets/{assetId}/approve", "post", false), new Route("/assets/{assetId}/disable", "post", false),
            new Route("/publications/{responseId}", "get", false), new Route("/review-queue", "get", false));

    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }
    private JsonNode operation(JsonNode spec, String path, String method) { return spec.get("paths").get(API + path).get(method); }
    private JsonNode models(JsonNode spec) { return spec.get("components").get("schemas"); }
    private MvcResult call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)).andReturn();
    }
    private MvcResult send(String path, Object payload) throws Exception {
        return call(post(API + path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)));
    }
    private Map<String, Long> revisions(long asset, long publication) { return Map.of("expectedRevision", asset, "expectedPublicationRevision", publication); }
    private void shape(JsonNode model, JsonNode value) {
        assertThat(value.propertyNames()).containsExactlyInAnyOrderElementsOf(model.get("properties").propertyNames());
        assertThat(model.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(value.propertyNames());
        for (String field : value.propertyNames()) if (value.get(field).isNull()) assertThat(model.get("properties").get(field).get("anyOf"))
                .anySatisfy(branch -> assertThat(branch.path("type").asString("")).isEqualTo("null"));
    }
    private void success(JsonNode spec, String path, String method, String model, int code, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(code);
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
        assertThat(actual.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(actual.getResponse().getHeaders("Set-Cookie")).isEmpty();
        assertThat(operation(spec, path, method).get("responses").get(Integer.toString(code)).get("content").get("application/json").get("schema").get("$ref").asString())
                .isEqualTo("#/components/schemas/ApiResponse" + model);
        if (model.equals("Void")) assertThat(data(actual).isNull()).isTrue(); else shape(models(spec).get(model), data(actual));
    }
    private void failure(JsonNode spec, String path, String method, MvcResult actual, int code, String error) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(code);
        assertThat(body(actual).get("data").isNull()).isTrue();
        assertThat(body(actual).get("error").get("errorCode").asString()).isEqualTo(error);
        assertThat(operation(spec, path, method).get("responses").get(Integer.toString(code)).get("x-error-codes"))
                .extracting(JsonNode::asString).contains(error);
    }

    @Test void twelveOperationsDeclareExactAdminJsonStatusHeaderAndStorageBoundaries() throws Exception {
        var spec = spec();
        for (var route : ROUTES) {
            var op = operation(spec, route.path(), route.method());
            assertThat(op.get("tags")).extracting(JsonNode::asString).containsExactly("Admin Audio");
            assertThat(op.get("security").size()).isEqualTo(1);
            assertThat(op.get("security").get(0).propertyNames()).containsExactly("bearerAuth");
            assertThat(op.get("responses").propertyNames()).filteredOn(c -> c.startsWith("2"))
                    .containsExactlyInAnyOrderElementsOf(route.replay() ? List.of("200", "201") : List.of("200"));
            assertThat(op.get("description").asString()).contains("current persisted ACCOUNT", "No refresh cookie or CSRF", "Practice is skipped", "NOT YET DONE");
            assertThat(op.get("responses").has("429")).isFalse();
            if (!route.method().equals("get")) {
                assertThat(op.get("requestBody").get("required").asBoolean()).isTrue();
                assertThat(op.get("requestBody").get("content").propertyNames()).containsExactly("application/json");
            }
            for (String code : op.get("responses").propertyNames()) assertThat(op.get("responses").get(code).get("headers").propertyNames())
                    .containsExactlyInAnyOrder("X-Request-ID", "Cache-Control");
        }
        assertThat(operation(spec, "/upload-tickets", "post").get("description").asString()).contains("external PUT", "If-None-Match: *", "upload:null", "original active authentication family");
        assertThat(operation(spec, "/assets/{assetId}/preview", "post").get("description").asString()).contains("external GET", "configured preview TTL", "no gameplay usedAt/deadline cap");
        assertThat(operation(spec, "/upload-tickets/{ticketId}/finalize", "post").get("responses").get("503").get("x-error-codes"))
                .extracting(JsonNode::asString).containsExactlyInAnyOrder("AUDIO_STORAGE_UNAVAILABLE", "AUDIO_VALIDATION_TIMEOUT");
        assertThat(operation(spec, "/assets/{assetId}/disable", "post").get("responses").has("503")).isFalse();
    }

    @Test void strictEmptyCommandsRequiredNullFieldsRevisionsAndPaginationMatchSchemas() throws Exception {
        var spec = spec(); var schemas = models(spec);
        for (String name : List.of("AudioCommandRequest", "AudioReviewRequest", "AudioUploadInitiationRequest", "AudioUploadPolicyRequest")) {
            var request = schemas.get(name); assertThat(request.get("additionalProperties").asBoolean()).isFalse();
            if (!name.equals("AudioCommandRequest")) assertThat(request.get("required")).extracting(JsonNode::asString)
                    .containsExactlyInAnyOrderElementsOf(request.get("properties").propertyNames());
        }
        assertThat(schemas.get("AudioCommandRequest").get("type").asString()).isEqualTo("object");
        assertThat(schemas.get("AudioCommandRequest").get("maxProperties").asInt()).isZero();
        for (String field : List.of("expectedRevision", "expectedPublicationRevision")) {
            var revision = schemas.get("AudioReviewRequest").get("properties").get(field);
            assertThat(revision.get("minimum").asLong()).isZero(); assertThat(revision.has("default")).isFalse();
        }
        assertThat(schemas.get("AudioUploadAcceptanceResponse").get("properties").get("status").get("enum"))
                .extracting(JsonNode::asString).containsExactly("DRAFT");
        for (String path : List.of("/assets", "/review-queue")) for (var parameter : operation(spec, path, "get").get("parameters")) {
            String name = parameter.get("name").asString();
            if (name.equals("page") || name.equals("size")) {
                boolean page = name.equals("page");
                assertThat(parameter.get("schema").get("maximum").asInt()).isEqualTo(page ? 10000 : 100);
                assertThat(parameter.get("schema").get("default").asInt()).isEqualTo(page ? 0 : 20);
            }
        }
        assertThat(schemas.get("AudioPresignedRequestResponse").get("properties").get("headers").get("additionalProperties").get("items").get("type").asString()).isEqualTo("string");
    }

    @Test void uploadFinalizeReviewAndCompletedReplayKeepActualNullableAndHistoricalContracts() throws Exception {
        var spec = spec(); audioAdmin("docs"); UUID request = UUID.randomUUID();
        var payload = Map.of("advisorResponseId", content.response, "requestId", request);
        var initiated = send("/upload-tickets", payload); success(spec, "/upload-tickets", "post", "AudioUploadTicketResponse", 201, initiated);
        assertThat(data(initiated).get("completedAssetId").isNull()).isTrue();
        shape(models(spec).get("AudioPresignedRequestResponse"), data(initiated).get("upload"));
        success(spec, "/upload-tickets", "post", "AudioUploadTicketResponse", 200, send("/upload-tickets", payload));
        String ticket = data(initiated).get("ticketId").asString();
        var accepted = send("/upload-tickets/" + ticket + "/finalize", Map.of());
        success(spec, "/upload-tickets/{ticketId}/finalize", "post", "AudioUploadAcceptanceResponse", 201, accepted);
        String id = data(accepted).get("assetId").asString();
        var draft = call(get(API + "/assets/" + id)); success(spec, "/assets/{assetId}", "get", "AudioAssetResponse", 200, draft);
        assertThat(data(draft).get("approvedAt").isNull()).isTrue();
        var list = call(get(API + "/assets").queryParam("advisorResponseId", content.response.toString()));
        success(spec, "/assets", "get", "PageResponseAudioAssetResponse", 200, list);
        var preview = send("/assets/" + id + "/preview", Map.of()); success(spec, "/assets/{assetId}/preview", "post", "AudioPresignedRequestResponse", 200, preview);
        failure(spec, "/assets/{assetId}/approve", "post", send("/assets/" + id + "/approve", revisions(0, 0)), 409, "AUDIO_APPROVAL_REQUIRES_CONTENT");
        assertThat(call(post("/api/admin/advisor-responses/" + content.response + "/approve").contentType(MediaType.APPLICATION_JSON).content("{\"expectedRevision\":0}")).getResponse().getStatus()).isEqualTo(200);
        var approved = send("/assets/" + id + "/approve", revisions(0, 0)); success(spec, "/assets/{assetId}/approve", "post", "AudioReviewResponse", 200, approved);
        shape(models(spec).get("AudioAssetResponse"), data(approved).get("asset"));
        shape(models(spec).get("AudioPublicationResponse"), data(approved).get("publication"));
        assertThat(data(approved).get("publication").get("eligible").asBoolean()).isTrue();
        var before = snapshot();
        failure(spec, "/assets/{assetId}/approve", "post", send("/assets/" + id + "/approve", revisions(1, 0)), 409, "CONCURRENT_MODIFICATION");
        var noop = send("/assets/" + id + "/approve", revisions(1, 1)); assertThat(data(noop)).isEqualTo(data(approved)); assertThat(snapshot()).isEqualTo(before);
        var disabled = send("/assets/" + id + "/disable", revisions(1, 1)); success(spec, "/assets/{assetId}/disable", "post", "AudioReviewResponse", 200, disabled);
        assertThat(data(disabled).get("asset").get("approvedAt")).isEqualTo(data(approved).get("asset").get("approvedAt"));
        assertThat(data(disabled).get("publication").get("assetId").isNull()).isTrue();
        var publication = call(get(API + "/publications/" + content.response)); success(spec, "/publications/{responseId}", "get", "AudioPublicationResponse", 200, publication);
        assertThat(data(publication).get("revision").asLong()).isEqualTo(2);
        audioNow = NOW.plusSeconds(300); before = snapshot(); clearInvocations(audioStorage);
        var replay = send("/upload-tickets/" + ticket + "/finalize", Map.of()); success(spec, "/upload-tickets/{ticketId}/finalize", "post", "AudioUploadAcceptanceResponse", 200, replay);
        assertThat(data(replay).get("status").asString()).isEqualTo("DRAFT");
        assertThat(data(replay).get("acceptedAt")).isEqualTo(data(accepted).get("acceptedAt"));
        var completed = send("/upload-tickets", payload); success(spec, "/upload-tickets", "post", "AudioUploadTicketResponse", 200, completed);
        assertThat(data(completed).get("upload").isNull()).isTrue(); assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @Test void absentPolicyPublicationEmptyQueueAndPolicyNoOpMatchDocumentedNullContracts() throws Exception {
        // Shared V20 fixtures normally persist a policy; remove only this test's owned legacy asset/policy to exercise absence.
        jdbc.update("DELETE FROM audio_assets WHERE id=?", content.legacyAsset);
        jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", content.policy);
        var spec = spec(); audioAdmin("docs"); var before = snapshot();
        var policy = call(get(API + "/upload-policy")); success(spec, "/upload-policy", "get", "AudioUploadPolicyResponse", 200, policy);
        assertThat(data(policy).get("policyId").isNull()).isTrue(); assertThat(data(policy).get("maxUploadBytes").asLong()).isEqualTo(20971520);
        var noop = call(put(API + "/upload-policy").contentType(MediaType.APPLICATION_JSON).content("{\"maxUploadBytes\":20971520,\"expectedRevision\":0}"));
        success(spec, "/upload-policy", "put", "AudioUploadPolicyResponse", 200, noop); assertThat(data(noop)).isEqualTo(data(policy));
        var publication = call(get(API + "/publications/" + content.response)); success(spec, "/publications/{responseId}", "get", "AudioPublicationResponse", 200, publication);
        assertThat(data(publication).get("assetId").isNull()).isTrue(); assertThat(data(publication).get("revision").asLong()).isZero();
        var queue = call(get(API + "/review-queue").queryParam("advisorResponseId", content.otherResponse.toString()));
        success(spec, "/review-queue", "get", "PageResponseAudioAssetResponse", 200, queue); assertThat(data(queue).get("content")).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        var changed = call(put(API + "/upload-policy").contentType(MediaType.APPLICATION_JSON).content("{\"maxUploadBytes\":10485760,\"expectedRevision\":0}"));
        success(spec, "/upload-policy", "put", "AudioUploadPolicyResponse", 200, changed); assertThat(data(changed).get("revision").asLong()).isEqualTo(1);
    }

    @Test void cleanupAtExpiryAllowsAnotherAdminAndReturnsNullWithoutDeletingReceipt() throws Exception {
        var spec = spec(); var owner = audioAdmin("owner"); var ticket = initiation.initiate(owner, content.response, UUID.randomUUID());
        audioAdmin("maintainer");
        failure(spec, "/upload-tickets/{ticketId}/finalize", "post", send("/upload-tickets/" + ticket.ticketId() + "/finalize", Map.of()), 403, "FORBIDDEN");
        failure(spec, "/upload-tickets/{ticketId}/cleanup", "post", send("/upload-tickets/" + ticket.ticketId() + "/cleanup", Map.of()), 409, "AUDIO_UPLOAD_NOT_EXPIRED");
        audioNow = ticket.expiresAt();
        var result = send("/upload-tickets/" + ticket.ticketId() + "/cleanup", Map.of()); success(spec, "/upload-tickets/{ticketId}/cleanup", "post", "Void", 200, result);
        assertThat(jdbc.queryForObject("SELECT status FROM audio_upload_tickets WHERE id=?", String.class, ticket.ticketId())).isEqualTo("PENDING");
    }

    @Test void strictMetadataQueriesLegacyPreviewAndRevokedFamilyHaveDocumentedFailures() throws Exception {
        var spec = spec(); var actor = audioAdmin("docs"); var before = snapshot(); clearInvocations(audioStorage);
        failure(spec, "/assets/{assetId}/preview", "post", send("/assets/" + content.legacyAsset + "/preview", Map.of()), 409, "AUDIO_LOCATION_UNAVAILABLE");
        failure(spec, "/upload-tickets/{ticketId}/finalize", "post", send("/upload-tickets/" + UUID.randomUUID() + "/finalize", Map.of("byteSize", 1)), 400, "INVALID_REQUEST");
        failure(spec, "/review-queue", "get", call(get(API + "/review-queue").queryParam("status", "")), 400, "INVALID_FILTER");
        failure(spec, "/assets", "get", call(get(API + "/assets").queryParam("advisorResponseId", content.response.toString()).queryParam("sort", "id")), 400, "INVALID_FILTER");
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.authSessionId()); before = snapshot();
        failure(spec, "/upload-policy", "get", call(get(API + "/upload-policy")), 403, "FORBIDDEN"); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void docsResolveAllReferencesAndDoNotReadStorageMutateDataOrExposeCapabilities() throws Exception {
        var actor = audioAdmin("docs"); initiation.initiate(actor, content.response, UUID.randomUUID());
        var before = snapshot(); clearInvocations(audioStorage, redis); var spec = spec();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage, redis);
        assertThat(spec.toString()).doesNotContain(accessToken, PASSWORD, "signature=public-fixture", "signature=public-preview", actor.accountId().toString());
        refs(spec, spec);
    }
    private void refs(JsonNode root, JsonNode node) {
        if (node.isObject() && node.has("$ref")) {
            String ref = node.get("$ref").asString(); assertThat(ref).startsWith("#/"); assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
        }
        if (node.isContainer()) for (var child : node) refs(root, child);
    }
}
