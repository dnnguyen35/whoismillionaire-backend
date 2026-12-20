package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PasswordChangeIntegrationTest extends AuthenticationHttpSupport {
    private static final String NEW = " New replacement password 123 ";

    @Test void changesPasswordRevokesAllSessionsAndRequiresNewPasswordOnLogin() throws Exception {
        var account = register();
        var result = mvc.perform(authPost("/api/auth/password/change", json.writeValueAsString(Map.of(
                "currentPassword", PASSWORD, "newPassword", NEW))).header(HttpHeaders.AUTHORIZATION, bearer(account)))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getCookie(cookies.refreshName()).getMaxAge()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL", Integer.class)).isZero();
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isUnauthorized());
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", NEW))))
                .andExpect(status().isOk());
    }

    @Test void incorrectOldPasswordAndGuestCannotMutateAccount() throws Exception {
        var account = register(); var before = snapshot();
        var result = mvc.perform(authPost("/api/auth/password/change", json.writeValueAsString(Map.of(
                "currentPassword", "wrong", "newPassword", NEW))).header(HttpHeaders.AUTHORIZATION, bearer(account)))
                .andExpect(status().isUnauthorized()).andReturn();
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
        var guest = guest(); before = snapshot();
        mvc.perform(authPost("/api/auth/password/change", json.writeValueAsString(Map.of(
                "currentPassword", PASSWORD, "newPassword", NEW))).header(HttpHeaders.AUTHORIZATION, bearer(guest)))
                .andExpect(status().isForbidden());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void lateCommitConstraintFailureRollsBackPasswordAndRevocationsAndSendsNoCookies() throws Exception {
        var account = register(); var before = snapshot();
        jdbc.execute("ALTER TABLE accounts ADD CONSTRAINT ck_password_test CHECK (password_changed_at = created_at)");
        // Move the existing timestamps earlier; the shared fixed Clock now creates an observable update.
        jdbc.update("UPDATE accounts SET created_at=DATEADD('SECOND', -1, created_at), updated_at=DATEADD('SECOND', -1, updated_at), password_changed_at=DATEADD('SECOND', -1, password_changed_at)");
        before = snapshot();
        try {
            var result = mvc.perform(authPost("/api/auth/password/change", json.writeValueAsString(Map.of(
                    "currentPassword", PASSWORD, "newPassword", NEW))).header(HttpHeaders.AUTHORIZATION, bearer(account)))
                    .andExpect(status().isConflict()).andReturn();
            assertThat(snapshot()).isEqualTo(before);
            assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).isEmpty();
        } finally { jdbc.execute("ALTER TABLE accounts DROP CONSTRAINT ck_password_test"); }
    }
}
