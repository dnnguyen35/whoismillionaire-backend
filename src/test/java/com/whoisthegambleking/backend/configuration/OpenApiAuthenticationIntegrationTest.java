package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.RedisConnectionFailureException;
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

/** Auth documentation/HTTP correspondence; existing signup/login suites retain their business branch matrices. */
class OpenApiAuthenticationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private SecurityProperties securityProperties;
    private JsonNode spec() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        return body(result);
    }

    private JsonNode operation(JsonNode spec, String path, String method) { return spec.get("paths").get(path).get(method); }
    private JsonNode schema(JsonNode spec, JsonNode node) { return node.has("$ref") ? spec.at(node.get("$ref").asString().substring(1)) : node; }
    private JsonNode dataType(JsonNode spec, JsonNode envelope) {
        var data = envelope.get("properties").get("data");
        return schema(spec, data.has("anyOf") ? data.get("anyOf").get(0) : data);
    }

    private void security(JsonNode op, String... required) {
        if (required.length == 0) assertThat(op.get("security").isEmpty()).isTrue();
        else {
            assertThat(op.get("security").size()).isEqualTo(1);
            assertThat(op.get("security").get(0).propertyNames()).containsExactlyInAnyOrder(required);
        }
    }

    @Test void allElevenOperationsHaveActualStatusesAndConjunctiveSecurity() throws Exception {
        var spec = spec();
        for (var row : List.of(
                List.of("/api/auth/csrf", "get", "200"), List.of("/api/auth/guest", "post", "201"),
                List.of("/api/auth/login", "post", "200"), List.of("/api/auth/register", "post", "202"),
                List.of("/api/auth/register", "get", "200"), List.of("/api/auth/register/resend", "post", "200"),
                List.of("/api/auth/register/verify", "post", "201"), List.of("/api/auth/upgrade", "post", "202"),
                List.of("/api/auth/upgrade", "get", "200"), List.of("/api/auth/upgrade/resend", "post", "200"),
                List.of("/api/auth/upgrade/verify", "post", "200"))) {
            var op = operation(spec, row.get(0), row.get(1));
            assertThat(op.get("summary").asString()).isNotBlank(); assertThat(op.get("description").asString()).isNotBlank();
            assertThat(op.get("responses").propertyNames()).filteredOn(code -> code.startsWith("2")).containsExactly(row.get(2));
            var expected = new java.util.ArrayList<String>();
            if (row.get(0).startsWith("/api/auth/upgrade")) expected.add("bearerAuth");
            if (row.get(1).equals("post")) expected.addAll(List.of("csrfHeader", "csrfCookie"));
            if (row.get(0).endsWith("/verify") || row.get(0).endsWith("/resend") ||
                    row.get(1).equals("get") && !row.get(0).endsWith("/csrf")) expected.add("signupCookie");
            security(op, expected.toArray(String[]::new));
        }
        for (var requirement : operation(spec, "/api/auth/refresh", "post").path("security")) {
            assertThat(requirement.has("signupCookie")).isFalse();
        }
    }

    @Test void headersOptionalStartCookieAndStageSpecificErrorsPreserveAdmissionAndOtpDistinctions() throws Exception {
        var spec = spec();
        for (String path : List.of("/api/auth/register", "/api/auth/upgrade")) {
            var start = operation(spec, path, "post");
            assertThat(start.get("parameters").size()).isEqualTo(1);
            var cookie = start.get("parameters").get(0);
            assertThat(cookie.get("name").asString()).isEqualTo(cookies.signupName());
            assertThat(cookie.get("in").asString()).isEqualTo("cookie"); assertThat(cookie.get("required").asBoolean()).isFalse();
            assertThat(start.get("responses").get("202").get("headers").has("Set-Cookie")).isTrue();
            assertThat(start.get("responses").get("503").get("headers").has("Set-Cookie")).isTrue();
            assertThat(start.get("responses").get("429").get("headers").get("Retry-After").get("$ref").asString()).endsWith("/RetryAfter");
            var resume = operation(spec, path, "get");
            assertThat(resume.get("responses").has("429")).isFalse();
            assertThat(resume.get("responses").get("503").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("SIGNUP_UNAVAILABLE");
            var resend = operation(spec, path + "/resend", "post");
            assertThat(resend.has("requestBody")).isFalse(); assertThat(resend.get("responses").has("415")).isFalse();
            var verify = operation(spec, path + "/verify", "post");
            assertThat(verify.get("responses").get("401").get("headers").has("Set-Cookie")).isTrue();
            assertThat(verify.get("responses").get("409").get("x-error-codes")).extracting(JsonNode::asString).contains("SIGNUP_ALREADY_COMPLETED", "REGISTRATION_CONFLICT");
        }
        var login = operation(spec, "/api/auth/login", "post");
        assertThat(login.get("responses").get("401").get("x-error-codes")).extracting(JsonNode::asString).contains("INVALID_CREDENTIALS");
        assertThat(login.get("responses").get("403").get("x-error-codes")).extracting(JsonNode::asString).containsExactly("INVALID_CSRF_TOKEN");
        assertThat(operation(spec, "/api/auth/csrf", "get").get("responses").has("429")).isFalse();
    }

    @Test void requestAndResponseSchemasReflectStrictJsonNormalizationPasswordPoliciesAndSafeExamples() throws Exception {
        var spec = spec(); var schemas = spec.get("components").get("schemas");
        for (String name : List.of("GuestRequest", "LoginRequest", "RegistrationRequest", "GuestUpgradeRequest", "SignupOtpVerifyRequest")) {
            assertThat(schemas.get(name).get("additionalProperties").asBoolean()).isFalse();
            assertThat(schemas.get(name).get("required").size()).isPositive();
        }
        var login = schemas.get("LoginRequest").get("properties");
        assertThat(login.get("password").path("minLength").asInt(0)).isZero();
        assertThat(login.get("password").get("maxLength").asInt()).isEqualTo(256);
        assertThat(login.get("password").get("writeOnly").asBoolean()).isTrue();
        assertThat(login.get("email").get("maxLength").asInt()).isEqualTo(512);
        assertThat(login.get("email").get("description").asString()).contains("padding", "254");
        for (String name : List.of("RegistrationRequest", "GuestUpgradeRequest")) {
            var password = schemas.get(name).get("properties").get("password");
            assertThat(password.get("minLength").asInt()).isEqualTo(15); assertThat(password.get("maxLength").asInt()).isEqualTo(128);
            assertThat(password.get("format").asString()).isEqualTo("password"); assertThat(password.has("example")).isFalse();
        }
        for (String name : List.of("GuestRequest", "RegistrationRequest")) {
            var avatar = schemas.get(name).get("properties").get("avatarCode");
            assertThat(avatar.get("anyOf").get(1).get("type").asString()).isEqualTo("null");
            assertThat(avatar.get("default").asString()).isEqualTo("AVATAR_01");
        }
        var otp = schemas.get("SignupOtpVerifyRequest").get("properties").get("otp");
        assertThat(otp.get("pattern").asString()).isEqualTo("[0-9]{6}"); assertThat(otp.get("writeOnly").asBoolean()).isTrue();
        assertThat(schemas.get("SignupPendingResponse").get("properties").propertyNames()).containsExactlyInAnyOrder("expiresAt", "resendAt");
        var access = schemas.get("AuthenticationResponse").get("properties").get("accessToken");
        assertThat(access.get("readOnly").asBoolean()).isTrue(); assertThat(access.get("example").asString()).isEqualTo("<ACCESS_TOKEN>");
        assertThat(schemas.get("CsrfResponse").get("properties").get("headerName").get("enum")).extracting(JsonNode::asString).containsExactly("X-CSRF-TOKEN");
    }

    private void success(JsonNode spec, String path, String method, MvcResult result) {
        var documented = operation(spec, path, method).get("responses").get(Integer.toString(result.getResponse().getStatus()));
        assertThat(documented).isNotNull();
        var envelope = schema(spec, documented.get("content").get("application/json").get("schema"));
        assertThat(body(result).propertyNames()).containsExactlyInAnyOrder("data", "error", "traceId");
        assertThat(body(result).get("error").isNull()).isTrue();
        assertThat(data(result).propertyNames()).containsExactlyInAnyOrderElementsOf(dataType(spec, envelope).get("properties").propertyNames());
        assertThat(body(result).get("traceId").asString()).isEqualTo(result.getResponse().getHeader("X-Request-ID"));
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        if (!result.getResponse().getHeaders("Set-Cookie").isEmpty()) assertThat(documented.get("headers").has("Set-Cookie")).isTrue();
    }

    @Test void actualGuestRegistrationLoginAndGuestUpgradePayloadsMatchTheirDocumentedSuccessContracts() throws Exception {
        var spec = spec();
        String origin = securityProperties.allowedOrigins().getFirst();
        var bootstrap = mvc.perform(get("/api/auth/csrf").header(HttpHeaders.ORIGIN, origin)).andExpect(status().isOk()).andReturn();
        assertThat(bootstrap.getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo(origin);
        assertThat(bootstrap.getResponse().getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
        success(spec, "/api/auth/csrf", "get", bootstrap);
        var guest = guest(); success(spec, "/api/auth/guest", "post", guest);
        String body = json.writeValueAsString(Map.of("email", "docs-member@example.test", "password", PASSWORD, "nickname", "Docs member"));
        var started = mvc.perform(authPost("/api/auth/register", body)).andExpect(status().isAccepted()).andReturn();
        success(spec, "/api/auth/register", "post", started); var signup = started.getResponse().getCookie(cookies.signupName());
        success(spec, "/api/auth/register", "get", mvc.perform(get("/api/auth/register").cookie(signup)).andExpect(status().isOk()).andReturn());
        var code = signupRedis.otp(signup.getValue(), signupSecrets, signupCipher);
        var verified = mvc.perform(authPost("/api/auth/register/verify", json.writeValueAsString(Map.of("otp", code))).cookie(signup))
                .andExpect(status().isCreated()).andReturn();
        success(spec, "/api/auth/register/verify", "post", verified);
        var logged = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "docs-member@example.test", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn(); success(spec, "/api/auth/login", "post", logged);
        var upgrade = mvc.perform(authPost("/api/auth/upgrade", json.writeValueAsString(Map.of("email", "docs-upgraded@example.test", "password", PASSWORD)))
                .header(HttpHeaders.AUTHORIZATION, bearer(guest))).andExpect(status().isAccepted()).andReturn();
        success(spec, "/api/auth/upgrade", "post", upgrade); var upgradeCookie = upgrade.getResponse().getCookie(cookies.signupName());
        success(spec, "/api/auth/upgrade", "get", mvc.perform(get("/api/auth/upgrade").cookie(upgradeCookie)
                .header(HttpHeaders.AUTHORIZATION, bearer(guest))).andExpect(status().isOk()).andReturn());
        var upgraded = mvc.perform(authPost("/api/auth/upgrade/verify", json.writeValueAsString(Map.of("otp", signupRedis.otp(upgradeCookie.getValue(), signupSecrets, signupCipher))))
                .cookie(upgradeCookie).header(HttpHeaders.AUTHORIZATION, bearer(guest))).andExpect(status().isOk()).andReturn();
        success(spec, "/api/auth/upgrade/verify", "post", upgraded);
        assertThat(data(upgraded).get("player").get("playerId")).isEqualTo(data(guest).get("player").get("playerId"));
    }

    private void error(JsonNode spec, String path, String method, MvcResult result, String code) {
        var documented = operation(spec, path, method).get("responses").get(Integer.toString(result.getResponse().getStatus()));
        assertThat(documented.get("x-error-codes")).extracting(JsonNode::asString).contains(code);
        assertThat(data(result).isNull()).isTrue(); assertThat(body(result).get("error").get("errorCode").asString()).isEqualTo(code);
        assertThat(body(result).get("error").propertyNames()).containsExactlyInAnyOrder("errorCode", "message", "details");
    }

    @Test void realCsrfAndRedisErrorsMatchStageSpecificDocumentationBeforeJsonOrOtpProcessing() throws Exception {
        var spec = spec();
        var csrf = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden()).andReturn(); error(spec, "/api/auth/login", "post", csrf, "INVALID_CSRF_TOKEN");
        String body = json.writeValueAsString(Map.of("email", "docs-pending@example.test", "password", PASSWORD, "nickname", "Pending"));
        var started = mvc.perform(authPost("/api/auth/register", body)).andExpect(status().isAccepted()).andReturn();
        Cookie cookie = started.getResponse().getCookie(cookies.signupName()); var before = snapshot();
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("fixture"));
        var quota = mvc.perform(post("/api/auth/guest").contentType(MediaType.APPLICATION_JSON).content("not-json"))
                .andExpect(status().isServiceUnavailable()).andReturn(); error(spec, "/api/auth/guest", "post", quota, "RATE_LIMIT_UNAVAILABLE");
        var pending = mvc.perform(get("/api/auth/register").cookie(cookie)).andExpect(status().isServiceUnavailable()).andReturn();
        error(spec, "/api/auth/register", "get", pending, "SIGNUP_UNAVAILABLE"); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void authDocumentFetchHasNoWritesOrQuotaAndDoesNotContainLiveCredentials() throws Exception {
        var before = snapshot(); clearInvocations(redis); var spec = spec();
        assertThat(spec.toString()).doesNotContain(PASSWORD, "fixture-hash", "encryptedOtp", "signupOwnerHash", "passwordHash");
        for (String name : Set.of("GuestRequest", "LoginRequest", "RegistrationRequest", "GuestUpgradeRequest", "SignupOtpVerifyRequest")) {
            assertThat(spec.get("components").get("schemas").has(name)).isTrue();
        }
        verifyNoInteractions(redis); assertThat(snapshot()).isEqualTo(before);
    }
}
