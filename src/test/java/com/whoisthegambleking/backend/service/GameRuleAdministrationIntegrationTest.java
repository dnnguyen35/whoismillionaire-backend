package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GameRuleAdministrationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private GameRuleAdministrationService administration;

    @AfterEach void clearAuthentication() { SecurityContextHolder.clearContext(); }

    private PlayerPrincipal admin() throws Exception {
        bootstrap.bootstrap("root@example.test", PASSWORD, "Administrator");
        var login = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of(
                "email", "root@example.test", "password", PASSWORD)))).andExpect(status().isOk()).andReturn();
        var jwt = decoder.decode(data(login).get("accessToken").asString());
        var authentication = new PlayerPrincipalConverter(Clock.fixed(NOW, ZoneOffset.UTC)).convert(jwt);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal) authentication.getPrincipal();
    }

    private GameRuleRequest input() {
        return new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30), new GameRuleRequest.Tier(0, 45),
                new GameRuleRequest.Tier(1, 60)), List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(500L, false)),
                10, 86400, true, true, true);
    }

    @Test
    void activeAdminCreatesCompleteVersionWithOneSafeAuditInTheSameTransaction() throws Exception {
        var actor = admin(); var id = administration.create(actor, input());
        assertThat(id.version()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT question_count FROM game_rule_sets WHERE id=?", Integer.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_rule_tiers WHERE rule_set_id=?", Integer.class, id)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_rule_levels WHERE rule_set_id=?", Integer.class, id)).isEqualTo(2);
        var audit = jdbc.queryForMap("SELECT * FROM admin_audit_logs WHERE action='GAME_RULE_CREATED'");
        assertThat(audit.get("ACTOR_ID")).isEqualTo(actor.playerId().toString());
        assertThat(audit.get("TARGET_ID")).isEqualTo(id.toString());
        assertThat(audit.get("SUMMARY")).isEqualTo("Created game rule version");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_rule_sets", Integer.class)).isEqualTo(1);
    }

    @Test
    void methodSecurityRejectsMissingOrPlayerAuthorityEvenWithAnAdminPrincipalArgument() throws Exception {
        var actor = admin(); var before = snapshot(); SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> administration.create(actor, input())).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        assertThatThrownBy(() -> administration.create(actor, input())).isInstanceOf(AccessDeniedException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void lockedAdminCannotCreateRulesWithAnOtherwiseValidOldAdminToken() throws Exception {
        var actor = admin(); jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", actor.accountId());
        var before = snapshot();
        assertThatThrownBy(() -> administration.create(actor, input())).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void invalidConfigurationCannotLeaveAnAuditOrPartialRuleVersion() throws Exception {
        var actor = admin(); var before = snapshot(); var valid = input();
        var invalid = new GameRuleRequest(valid.tiers(), List.of(valid.levels().getFirst()), 10, 86400, true, true, true);
        assertThatThrownBy(() -> administration.create(actor, invalid)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void auditConstraintFailureRollsBackTheNewRootTiersAndLevels() throws Exception {
        var actor = admin(); var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_rule_audit_test CHECK (action <> 'GAME_RULE_CREATED')");
        try {
            assertThatThrownBy(() -> administration.create(actor, input())).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_rule_audit_test"); }
    }
}
