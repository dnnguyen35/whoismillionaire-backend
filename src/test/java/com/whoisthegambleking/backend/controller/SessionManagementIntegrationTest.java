package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SessionManagementIntegrationTest extends AuthenticationHttpSupport {
    @Test void listsOnlyOwnedSessionsWithSafeFieldsAndBoundedPagination() throws Exception {
        var mine = guest();
        guest();
        var result = mvc.perform(get("/api/auth/sessions").header(HttpHeaders.AUTHORIZATION, bearer(mine)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].current").value(true)).andReturn();
        assertThat(data(result).get("content").get(0).propertyNames()).containsExactlyInAnyOrder(
                "authSessionId", "principalType", "createdAt", "expiresAt", "revokedAt", "current");
        mvc.perform(get("/api/auth/sessions").param("size", "101").header(HttpHeaders.AUTHORIZATION, bearer(mine)))
                .andExpect(status().isBadRequest());
    }

    @Test void currentLogoutRevokesRefreshClearsCookiesAndRemainsIdempotent() throws Exception {
        var mine = guest();
        String token = bearer(mine);
        var result = mvc.perform(authPost("/api/auth/logout", "").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getCookie(cookies.refreshName()).getMaxAge()).isZero();
        assertThat(result.getResponse().getCookie(cookies.csrfName()).getMaxAge()).isZero();
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions", Boolean.class)).isTrue();
        mvc.perform(authPost("/api/auth/refresh", "").cookie(mine.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/players/me").header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isOk());
        mvc.perform(authPost("/api/auth/logout", "").header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isOk());
    }

    @Test void foreignSessionCannotBeRevokedAndFailurePreservesCookiesAndRows() throws Exception {
        var mine = guest(); var other = guest(); var before = snapshot();
        var result = mvc.perform(authPost("/api/auth/sessions/" + data(other).get("authSessionId").asString() + "/revoke", "")
                .header(HttpHeaders.AUTHORIZATION, bearer(mine)))
                .andExpect(status().isNotFound()).andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void accountCanRevokeAnotherOwnedSessionThenLogoutAll() throws Exception {
        var first = register();
        var second = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        var revoked = mvc.perform(authPost("/api/auth/sessions/" + data(second).get("authSessionId").asString() + "/revoke", "")
                .header(HttpHeaders.AUTHORIZATION, bearer(first))).andExpect(status().isOk()).andReturn();
        assertThat(revoked.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM auth_sessions WHERE id=?", Boolean.class,
                UUID.fromString(data(second).get("authSessionId").asString()))).isTrue();
        mvc.perform(authPost("/api/auth/logout-all", "").header(HttpHeaders.AUTHORIZATION, bearer(first))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL", Integer.class)).isZero();
    }

    @Test void logoutStillRequiresCsrfWithBearerAndDoesNotChangeRowsOnDenial() throws Exception {
        var mine = guest(); var before = snapshot();
        mvc.perform(post("/api/auth/logout").header(HttpHeaders.AUTHORIZATION, bearer(mine)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.errorCode").value("INVALID_CSRF_TOKEN"));
        assertThat(snapshot()).isEqualTo(before);
    }
}
