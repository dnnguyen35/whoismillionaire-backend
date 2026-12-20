package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.service.ResetMailCipher;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Generator/HTTP correspondence; existing lifecycle suites retain business branch coverage. */
class OpenApiAccountLifecycleIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private ResetMailCipher cipher;

    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }

    private JsonNode op(JsonNode spec, String path, String method) { return spec.get("paths").get(path).get(method); }

    private void security(JsonNode operation, String... schemes) {
        assertThat(operation.get("security").size()).isEqualTo(1);
        assertThat(operation.get("security").get(0).propertyNames()).containsExactlyInAnyOrder(schemes);
    }

    private void success(JsonNode operation, String status, MvcResult actual) {
        assertThat(actual.getResponse().getStatus()).isEqualTo(Integer.parseInt(status));
        assertThat(operation.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2")).containsExactly(status);
        assertThat(body(actual).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(actual).get("error").isNull()).isTrue();
        assertThat(body(actual).get("traceId").asString()).isEqualTo(actual.getResponse().getHeader("X-Request-ID"));
    }

    @Test void elevenOperationsUseConjunctiveCredentialsAndActualSuccessStatuses() throws Exception {
        var spec = spec();
        for (String path : List.of("/api/auth/refresh", "/api/auth/logout", "/api/auth/logout-all",
                "/api/auth/sessions/{sessionId}/revoke", "/api/auth/password/change", "/api/auth/password/forgot", "/api/auth/password/reset")) {
            var operation = op(spec, path, "post");
            if (path.endsWith("refresh")) security(operation, "csrfHeader", "csrfCookie", "refreshCookie");
            else if (path.endsWith("forgot") || path.endsWith("reset")) security(operation, "csrfHeader", "csrfCookie");
            else security(operation, "bearerAuth", "csrfHeader", "csrfCookie");
            assertThat(operation.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2"))
                    .containsExactly(path.endsWith("forgot") ? "202" : "200");
            assertThat(operation.get("description").asString()).contains("CSRF");
        }
        for (var row : List.of(List.of("/api/auth/sessions", "get"), List.of("/api/players/me", "get"),
                List.of("/api/players/me", "patch"), List.of("/api/players/me/avatar-options", "get"))) {
            var operation = op(spec, row.get(0), row.get(1));
            security(operation, "bearerAuth");
            assertThat(operation.get("summary").asString()).isNotBlank();
            assertThat(operation.get("responses").propertyNames()).filteredOn(s -> s.startsWith("2")).containsExactly("200");
            assertThat(operation.get("responses").has("429")).isFalse();
        }
    }

    @Test void headersErrorsPaginationAndNoBodyRefreshDescribeTheirDistinctBoundaries() throws Exception {
        var spec = spec();
        var refresh = op(spec, "/api/auth/refresh", "post");
        assertThat(refresh.has("requestBody")).isFalse();
        assertThat(refresh.path("parameters").isEmpty()).isTrue();
        assertThat(refresh.get("description").asString()).contains("no body bytes", "no query string", "Serialize refresh", "revokes the family");
        assertThat(refresh.get("responses").get("401").get("x-error-codes")).extracting(JsonNode::asString).contains("INVALID_REFRESH_TOKEN");
        for (String code : List.of("200", "401", "403")) assertThat(refresh.get("responses").get(code).get("headers").has("Set-Cookie")).isTrue();
        assertThat(refresh.get("responses").get("500").get("headers").has("Set-Cookie")).isFalse();
        assertThat(refresh.get("responses").get("429").get("headers").get("Retry-After").get("$ref").asString()).endsWith("/RetryAfter");
        var list = op(spec, "/api/auth/sessions", "get");
        for (var parameter : list.get("parameters")) {
            boolean page = parameter.get("name").asString().equals("page");
            assertThat(parameter.get("schema").get("minimum").asInt()).isEqualTo(page ? 0 : 1);
            assertThat(parameter.get("schema").get("maximum").asInt()).isEqualTo(page ? 100000 : 100);
            assertThat(parameter.get("schema").get("default").asInt()).isEqualTo(page ? 0 : 20);
        }
        assertThat(op(spec, "/api/auth/sessions/{sessionId}/revoke", "post").get("responses").get("404").get("x-error-codes"))
                .extracting(JsonNode::asString).containsExactly("SESSION_NOT_FOUND");
        assertThat(op(spec, "/api/auth/password/change", "post").get("responses").get("401").get("x-error-codes"))
                .extracting(JsonNode::asString).contains("INVALID_CURRENT_PASSWORD");
        assertThat(op(spec, "/api/auth/password/reset", "post").get("responses").get("400").get("x-error-codes"))
                .extracting(JsonNode::asString).contains("INVALID_RESET_TOKEN");
        assertThat(op(spec, "/api/auth/password/forgot", "post").get("responses").get("202").get("headers").has("Set-Cookie")).isFalse();
    }

    @Test void strictSchemasSeparateExistingPasswordNewPasswordResetSecretAndRequiredProfileFields() throws Exception {
        var schemas = spec().get("components").get("schemas");
        for (String name : List.of("PasswordChangeRequest", "PasswordForgotRequest", "PasswordResetRequest", "PlayerProfileUpdateRequest")) {
            var schema = schemas.get(name);
            assertThat(schema.get("additionalProperties").asBoolean()).isFalse();
            assertThat(schema.get("required")).extracting(JsonNode::asString).containsExactlyInAnyOrderElementsOf(schema.get("properties").propertyNames());
        }
        var change = schemas.get("PasswordChangeRequest").get("properties");
        assertThat(change.get("currentPassword").path("minLength").asInt(0)).isZero();
        assertThat(change.get("currentPassword").get("maxLength").asInt()).isEqualTo(256);
        for (String name : List.of("PasswordChangeRequest", "PasswordResetRequest")) {
            var password = schemas.get(name).get("properties").get("newPassword");
            assertThat(password.get("writeOnly").asBoolean()).isTrue();
            assertThat(password.get("minLength").asInt()).isEqualTo(15);
            assertThat(password.get("maxLength").asInt()).isEqualTo(128);
            assertThat(password.get("description").asString()).contains("code points", "256 UTF-16", "never trim");
            assertThat(password.has("example")).isFalse();
        }
        var reset = schemas.get("PasswordResetRequest").get("properties").get("token");
        assertThat(reset.get("writeOnly").asBoolean()).isTrue();
        assertThat(reset.get("minLength").asInt()).isEqualTo(43);
        assertThat(reset.get("maxLength").asInt()).isEqualTo(43);
        assertThat(reset.path("format").asString("")).isNotEqualTo("uuid");
        var session = schemas.get("AuthSessionResponse");
        assertThat(session.get("required")).extracting(JsonNode::asString).contains("revokedAt", "current");
        assertThat(session.get("properties").get("revokedAt").get("anyOf").get(1).get("type").asString()).isEqualTo("null");
        assertThat(schemas.get("AccessTokenResponse").get("properties").get("accessToken").get("readOnly").asBoolean()).isTrue();
        assertThat(schemas.get("PlayerProfileUpdateRequest").get("properties").get("avatarCode").has("anyOf")).isFalse();
    }

    @Test void realRefreshProfileAndSessionResponsesMatchDocumentedShapesAndCookieClearing() throws Exception {
        var spec = spec(); var mine = guest();
        var refreshed = mvc.perform(authPost("/api/auth/refresh", "").cookie(mine.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isOk()).andReturn();
        success(op(spec, "/api/auth/refresh", "post"), "200", refreshed);
        assertThat(data(refreshed).propertyNames()).containsExactlyInAnyOrder("accessToken", "expiresAt");
        assertThat(refreshed.getResponse().getCookie(cookies.refreshName()).getValue()).isNotEqualTo(mine.getResponse().getCookie(cookies.refreshName()).getValue());
        var updated = mvc.perform(patch("/api/players/me").header(HttpHeaders.AUTHORIZATION, bearer(mine))
                .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"  Quiz   Player  \",\"avatarCode\":\"AVATAR_02\"}"))
                .andExpect(status().isOk()).andReturn();
        success(op(spec, "/api/players/me", "patch"), "200", updated);
        assertThat(data(updated).get("nickname").asString()).isEqualTo("Quiz Player");
        assertThat(data(updated).get("playerId")).isEqualTo(data(mine).get("player").get("playerId"));
        var listed = mvc.perform(get("/api/auth/sessions").header(HttpHeaders.AUTHORIZATION, bearer(mine))).andExpect(status().isOk()).andReturn();
        success(op(spec, "/api/auth/sessions", "get"), "200", listed);
        assertThat(data(listed).get("content").get(0).get("revokedAt").isNull()).isTrue();
        var revoked = mvc.perform(authPost("/api/auth/sessions/" + data(mine).get("authSessionId").asString() + "/revoke", "")
                .header(HttpHeaders.AUTHORIZATION, bearer(mine))).andExpect(status().isOk()).andReturn();
        success(op(spec, "/api/auth/sessions/{sessionId}/revoke", "post"), "200", revoked);
        assertThat(data(revoked).isNull()).isTrue();
        assertThat(revoked.getResponse().getCookie(cookies.refreshName()).getMaxAge()).isZero();
        assertThat(revoked.getResponse().getCookie(cookies.csrfName()).getMaxAge()).isZero();
    }

    @Test void realRecoveryIsGenericAndResetConsumesSecretWithCookieClearing() throws Exception {
        var spec = spec(); register();
        var known = mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"member@example.test\"}"))
                .andExpect(status().isAccepted()).andReturn();
        var unknown = mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"missing@example.invalid\"}"))
                .andExpect(status().isAccepted()).andReturn();
        success(op(spec, "/api/auth/password/forgot", "post"), "202", known);
        success(op(spec, "/api/auth/password/forgot", "post"), "202", unknown);
        assertThat(data(known).isNull()).isTrue(); assertThat(data(unknown).isNull()).isTrue();
        var row = jdbc.queryForMap("SELECT t.id,m.encrypted_credential FROM password_reset_tokens t JOIN password_mail_outbox m ON m.reset_token_id=t.id WHERE t.consumed_at IS NULL");
        var secret = cipher.reveal((String) row.get("ENCRYPTED_CREDENTIAL"), (UUID) row.get("ID"));
        var result = mvc.perform(authPost("/api/auth/password/reset", json.writeValueAsString(Map.of("token", secret, "newPassword", "Another valid password 123"))))
                .andExpect(status().isOk()).andReturn();
        success(op(spec, "/api/auth/password/reset", "post"), "200", result);
        assertThat(data(result).isNull()).isTrue();
        assertThat(result.getResponse().getCookie(cookies.refreshName()).getMaxAge()).isZero();
        assertThat(result.getResponse().getCookie(cookies.csrfName()).getMaxAge()).isZero();
        assertThat(spec.toString()).doesNotContain(secret);
    }

    @Test void documentationFetchDoesNotWriteOrCallRedisOrExposeLiveCredentials() throws Exception {
        var mine = guest(); var before = snapshot(); clearInvocations(redis);
        var spec = spec();
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(redis);
        assertThat(spec.toString()).doesNotContain(data(mine).get("accessToken").asString(),
                mine.getResponse().getCookie(cookies.refreshName()).getValue(), PASSWORD);
    }
}
