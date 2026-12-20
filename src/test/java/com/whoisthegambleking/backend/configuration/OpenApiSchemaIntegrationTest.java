package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generated document/actual HTTP boundary, not record accessors or framework defaults. */
class OpenApiSchemaIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private BuildProperties build;

    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }

    private JsonNode resolved(JsonNode root, JsonNode schema) {
        return schema.has("$ref") ? root.at(schema.get("$ref").asString().substring(1)) : schema;
    }

    private JsonNode envelope(JsonNode root, String path, String method) {
        var media = root.get("paths").get(path).get(method).get("responses").get("200").get("content");
        assertThat(media.has("application/json")).isTrue();
        var schema = media.get("application/json").get("schema");
        return resolved(root, schema);
    }

    private JsonNode nonNull(JsonNode schema) {
        assertThat(schema.get("anyOf").size()).isEqualTo(2);
        assertThat(schema.get("anyOf").get(1).get("type").asString()).isEqualTo("null");
        return schema.get("anyOf").get(0);
    }

    @Test void metadataUsesMavenVersionAndRelativeServerEvenWithHostOrForwardedHeaders() throws Exception {
        var response = mvc.perform(get("/v3/api-docs").header("Host", "untrusted.example.invalid")
                .header("X-Forwarded-Host", "forwarded.example.invalid")).andExpect(status().isOk()).andReturn();
        var value = body(response);
        assertThat(value.get("openapi").asString()).isEqualTo("3.1.0");
        assertThat(value.get("info").get("title").asString()).isEqualTo("Gambleking Backend API");
        assertThat(value.get("info").get("version").asString()).isEqualTo(build.getVersion());
        assertThat(value.get("servers").size()).isEqualTo(1);
        assertThat(value.get("servers").get(0).get("url").asString()).isEqualTo("/");
        assertThat(spec().get("servers")).isEqualTo(value.get("servers"));
        var properties = new Properties();
        try (var input = getClass().getResourceAsStream("/META-INF/build-info.properties")) { properties.load(input); }
        assertThat(properties.getProperty("build.version")).isEqualTo(build.getVersion());
        assertThat(properties).doesNotContainKey("build.time");
    }

    @Test void allApplicationOperationsHaveUniqueIdentityAndOneDeclaredPrimaryTag() throws Exception {
        var value = spec(); var tags = new HashSet<String>();
        for (var tag : value.get("tags")) tags.add(tag.get("name").asString());
        assertThat(tags).hasSize(16).contains("Authentication", "Challenge", "Lifelines", "Admin Statistics");
        var ids = new ArrayList<String>();
        for (var path : value.get("paths")) {
            for (var operation : path) {
                ids.add(operation.get("operationId").asString());
                assertThat(operation.get("tags").size()).isEqualTo(1);
                assertThat(tags).contains(operation.get("tags").get(0).asString());
            }
        }
        assertThat(ids).hasSize(81).doesNotHaveDuplicates();
        assertThat(value.at("/paths/~1api~1game-sessions/post/operationId").asString()).isEqualTo("gameSession_create");
        assertThat(value.at("/paths/~1api~1auth~1register~1verify/post/operationId").asString()).isEqualTo("registration_verify");
        assertThat(value.get("paths").get("/api/game-sessions/{sessionId}/lifelines/fifty-fifty").get("post").get("tags").get(0).asString()).isEqualTo("Lifelines");
    }

    @Test void fiveSecuritySchemesDescribeConfiguredCookiesAndMaskedHeaderWithoutInventingGlobalAuth() throws Exception {
        var value = spec();
        assertThat(value.path("security").isMissingNode() || value.path("security").isEmpty()).isTrue();
        var schemes = value.get("components").get("securitySchemes");
        assertThat(schemes.propertyNames()).containsExactlyInAnyOrder("bearerAuth", "csrfHeader", "csrfCookie", "refreshCookie", "signupCookie");
        assertThat(schemes.get("bearerAuth").get("scheme").asString()).isEqualTo("bearer");
        assertThat(schemes.get("bearerAuth").get("type").asString()).isEqualTo("http");
        assertThat(schemes.get("csrfHeader").get("name").asString()).isEqualTo("X-CSRF-TOKEN");
        assertThat(schemes.get("csrfHeader").get("in").asString()).isEqualTo("header");
        assertThat(schemes.get("csrfHeader").get("description").asString()).contains("Masked", "AND");
        for (String kind : List.of("csrf", "refresh", "signup")) {
            var scheme = schemes.get(kind + "Cookie");
            assertThat(scheme.get("type").asString()).isEqualTo("apiKey");
            assertThat(scheme.get("in").asString()).isEqualTo("cookie");
            assertThat(scheme.get("name").asString()).isEqualTo(switch (kind) {
                case "csrf" -> cookies.csrfName(); case "refresh" -> cookies.refreshName(); default -> cookies.signupName();
            });
            assertThat(scheme.get("description").asString()).contains("HttpOnly", "SameSite=Lax", "__Host-gk-" + kind, "gk-" + kind);
        }
    }

    @Test void genericArrayPageAndVoidEnvelopesKeepRequiredKeysAndExplicitNullWithoutLosingConcreteTypes() throws Exception {
        var value = spec();
        var array = envelope(value, "/api/players/me/avatar-options", "get");
        assertThat(array.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(resolved(value, nonNull(array.get("properties").get("data"))).has("items")).isTrue();
        nonNull(array.get("properties").get("error"));
        var pageEnvelope = envelope(value, "/api/game-sessions/history", "get");
        var page = resolved(value, nonNull(pageEnvelope.get("properties").get("data")));
        assertThat(page.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        assertThat(page.get("properties").get("totalElements").get("format").asString()).isEqualTo("int64");
        assertThat(page.get("properties").get("content").has("items")).isTrue();
        var empty = envelope(value, "/api/auth/logout", "post");
        assertThat(empty.get("properties").get("data").get("type").asString()).isEqualTo("null");
    }

    @Test void sharedFailuresAndHeadersMatchRealHttpEnvelopesWithoutPropagatingEveryAdviceErrorToEveryEndpoint() throws Exception {
        var value = spec(); var components = value.get("components");
        var failure = components.get("schemas").get("ApiFailure");
        assertThat(failure.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(failure.get("properties").get("data").get("type").asString()).isEqualTo("null");
        var error = resolved(value, failure.get("properties").get("error"));
        assertThat(error.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("errorCode", "message", "details");
        var codes = resolved(value, error.get("properties").get("errorCode")).get("enum");
        assertThat(codes).extracting(JsonNode::asString).contains(ErrorCode.INVALID_TOKEN.name(), ErrorCode.VALIDATION_ERROR.name());
        assertThat(components.get("responses").propertyNames()).containsExactlyInAnyOrder("ApiFailure", "ValidationFailure");
        assertThat(components.get("headers").propertyNames()).containsExactlyInAnyOrder("XRequestId", "RetryAfter", "SetCookie", "CacheControl");
        var categoryResponses = value.get("paths").get("/api/question-categories").get("get").get("responses");
        assertThat(categoryResponses.propertyNames()).containsExactlyInAnyOrder("200", "401", "500");
        assertThat(categoryResponses.get("401").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("INVALID_TOKEN");
        assertThat(categoryResponses.get("500").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("INTERNAL_ERROR");
        var success = mvc.perform(get("/api/question-categories")).andExpect(status().isOk()).andReturn();
        assertThat(body(success).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(success).get("error").isNull()).isTrue();
        assertThat(body(success).get("traceId").asString()).isEqualTo(success.getResponse().getHeader("X-Request-ID"));
        var denied = mvc.perform(get("/api/players/me")).andExpect(status().isUnauthorized()).andReturn();
        assertThat(data(denied).isNull()).isTrue(); assertThat(body(denied).get("error").get("errorCode").asString()).isEqualTo("UNAUTHENTICATED");
        var invalid = mvc.perform(authPost("/api/auth/guest", "{}")).andExpect(status().isBadRequest()).andReturn();
        assertThat(data(invalid).isNull()).isTrue();
        assertThat(body(invalid).get("error").get("errorCode").asString()).isEqualTo("VALIDATION_ERROR");
        assertThat(body(invalid).get("error").get("details").size()).isPositive();
    }

    @Test void allLocalReferencesResolveAndInjectedInfrastructureNeverBecomesClientParametersOrModelsWithoutWrites() throws Exception {
        var before = snapshot(); clearInvocations(redis); var value = spec(); checkRefs(value, value);
        for (var path : value.get("paths")) {
            for (var operation : path) {
                for (var parameter : operation.path("parameters")) {
                    assertThat(parameter.get("name").asString()).isNotIn("principal", "authentication", "token", "request", "response", "actor");
                }
            }
        }
        assertThat(value.get("components").get("schemas").propertyNames()).doesNotContain("PlayerPrincipal", "Authentication", "CsrfToken", "HttpServletRequest", "HttpServletResponse");
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
    }

    private void checkRefs(JsonNode root, JsonNode node) {
        if (node.isObject()) {
            if (node.has("$ref")) {
                String ref = node.get("$ref").asString(); assertThat(ref).startsWith("#/");
                assertThat(root.at(ref.substring(1)).isMissingNode()).as(ref).isFalse();
            }
            node.properties().forEach(entry -> checkRefs(root, entry.getValue()));
        } else if (node.isArray()) for (var item : node) checkRefs(root, item);
    }
}
