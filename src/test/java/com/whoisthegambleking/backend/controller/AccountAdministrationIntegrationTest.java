package com.whoisthegambleking.backend.controller;

import com.whoisthegambleking.backend.service.AdminBootstrapService;
import com.whoisthegambleking.backend.configuration.BootstrapAdminConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AccountAdministrationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private AdminBootstrapService bootstrap;
    private MvcResult admin() throws Exception {
        bootstrap.bootstrap("root@example.test", PASSWORD, "Administrator");
        return mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "root@example.test", "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
    }
    private UUID memberId() { return jdbc.queryForObject("SELECT id FROM accounts WHERE email='member@example.test'", UUID.class); }
    private String path(UUID id) { return "/api/admin/accounts/" + id + "/status"; }

    @Test void ordinaryConfigurationHasNoBootstrapRunnerOrAccountCreation() {
        var bootstrap = mock(AdminBootstrapService.class);
        new ApplicationContextRunner().withUserConfiguration(BootstrapAdminConfiguration.class)
                .withBean(AdminBootstrapService.class, () -> bootstrap)
                .run(context -> assertThat(context).doesNotHaveBean("bootstrapAdminRunner"));
        verifyNoInteractions(bootstrap);
    }

    @Test void explicitBootstrapIsAtomicIdempotentAndCannotPromoteAnExistingPlayer() throws Exception {
        var admin = admin(); var before = snapshot();
        bootstrap.bootstrap(" ROOT@EXAMPLE.TEST ", " Another bootstrap password ", "Changed name");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(decoder.decode(data(admin).get("accessToken").asString()).getClaimAsStringList("roles")).containsExactly("ADMIN");
        register(); before = snapshot();
        assertThatThrownBy(() -> bootstrap.bootstrap("member@example.test", PASSWORD, "Admin"))
                .isInstanceOf(com.whoisthegambleking.backend.exception.AppException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void bootstrapAuditFailureRollsBackAccountAndPlayer() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_bootstrap_audit_test CHECK (action <> 'ADMIN_BOOTSTRAPPED')");
        try {
            assertThatThrownBy(() -> bootstrap.bootstrap("root@example.test", PASSWORD, "Administrator"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_bootstrap_audit_test"); }
    }

    @Test void adminLocksAndUnlocksWithAuditAndNeverResurrectsOldCredentials() throws Exception {
        var member = register(); var admin = admin();
        mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"member@example.test\"}")).andExpect(status().isAccepted());
        var result = mvc.perform(patch(path(memberId())).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(data(result).propertyNames()).containsExactlyInAnyOrder("accountId", "status", "updatedAt");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions WHERE player_id=? AND revoked_at IS NULL", Integer.class,
                UUID.fromString(data(member).get("player").get("playerId").asString()))).isZero();
        assertThat(jdbc.queryForObject("SELECT consumed_at IS NOT NULL FROM password_reset_tokens", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='ACCOUNT_STATUS_CHANGED'", Integer.class)).isEqualTo(1);
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isUnauthorized());
        mvc.perform(patch(path(memberId())).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk());
        mvc.perform(authPost("/api/auth/refresh", "").cookie(member.getResponse().getCookie(cookies.refreshName())))
                .andExpect(status().isUnauthorized());
        mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", "member@example.test", "password", PASSWORD))))
                .andExpect(status().isOk());
    }

    @Test void playerAnonymousAndSelfLockCannotChangeStatus() throws Exception {
        var member = register(); var admin = admin(); var before = snapshot();
        mvc.perform(patch(path(memberId())).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(patch(path(memberId())).header(HttpHeaders.AUTHORIZATION, bearer(member))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isForbidden());
        var adminId = jdbc.queryForObject("SELECT id FROM accounts WHERE email='root@example.test'", UUID.class);
        mvc.perform(patch(path(adminId)).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isForbidden());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void auditCommitFailureRollsBackLockAndCredentialRevocations() throws Exception {
        register(); var admin = admin();
        mvc.perform(authPost("/api/auth/password/forgot", "{\"email\":\"member@example.test\"}")).andExpect(status().isAccepted());
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_status_audit_test CHECK (action <> 'ACCOUNT_STATUS_CHANGED')");
        try {
            mvc.perform(patch(path(memberId())).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                    .andExpect(status().isConflict());
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_status_audit_test"); }
    }

    @Test void storedAdminLockIsRecheckedDespiteAStillValidSignedAdminToken() throws Exception {
        register(); var admin = admin();
        jdbc.update("UPDATE accounts SET status='LOCKED' WHERE email='root@example.test'"); var before = snapshot();
        mvc.perform(patch(path(memberId())).header(HttpHeaders.AUTHORIZATION, bearer(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isForbidden());
        assertThat(snapshot()).isEqualTo(before);
    }
}
