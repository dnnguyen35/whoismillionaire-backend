package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.GameRuleActivationResponse;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GameRuleActivationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameRuleAdministrationService administration;

    @AfterEach void clearAuthentication() { SecurityContextHolder.clearContext(); }

    private Authentication admin(String email) throws Exception {
        bootstrap.bootstrap(email, PASSWORD, "Administrator");
        var login = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        return new PlayerPrincipalConverter(Clock.fixed(NOW, ZoneOffset.UTC))
                .convert(decoder.decode(data(login).get("accessToken").asString()));
    }

    private GameRuleRequest definition() {
        return new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30), new GameRuleRequest.Tier(0, 45),
                new GameRuleRequest.Tier(1, 60)), List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(500L, false)),
                10, 86400, true, true, true);
    }

    private <T> T as(Authentication authentication, Supplier<T> work) {
        var context = SecurityContextHolder.createEmptyContext(); context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        try { return work.get(); } finally { SecurityContextHolder.clearContext(); }
    }

    private GameRuleActivationResponse activate(Authentication actor, UUID target, long revision) {
        return as(actor, () -> administration.activate((PlayerPrincipal) actor.getPrincipal(), GameMode.CHALLENGE, target, revision));
    }

    // Historical database setup only; the current admin API cannot select another rule.
    private void seedActivation(UUID ruleSetId) {
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'",
                ruleSetId, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
    }

    @Test void firstReplacementSameTargetAndStaleRequestsAreAllDisabledWithoutWrites() throws Exception {
        var actor = admin("root@example.test");
        var first = versions.create(definition());
        var second = versions.create(definition());
        var before = snapshot();
        assertThatThrownBy(() -> activate(actor, first, 0)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GAME_RULE_MUTATION_DISABLED));
        assertThat(snapshot()).isEqualTo(before);
        seedActivation(first);
        var selected = snapshot();
        for (long revision : List.of(0L, 1L)) {
            assertThatThrownBy(() -> activate(actor, first, revision)).isInstanceOfSatisfying(AppException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GAME_RULE_MUTATION_DISABLED));
        }
        assertThatThrownBy(() -> activate(actor, second, 1)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GAME_RULE_MUTATION_DISABLED));
        assertThat(snapshot()).isEqualTo(selected);
        assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_rule_activations", UUID.class)).isEqualTo(first);
    }

    @Test void activationMethodSecurityRequiresAdminAuthorityBeforeAnyWrite() throws Exception {
        var actor = admin("root@example.test"); var target = versions.create(definition()); var before = snapshot();
        var principal = (PlayerPrincipal) actor.getPrincipal();
        assertThatThrownBy(() -> administration.activate(principal, GameMode.CHALLENGE, target, 0L))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        var playerAuthority = UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of(new SimpleGrantedAuthority("ROLE_PLAYER")));
        assertThatThrownBy(() -> activate(playerAuthority, target, 0)).isInstanceOf(AccessDeniedException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void revokedAdminSessionCannotActivateWithOldAdminCredentials() throws Exception {
        var actor = admin("root@example.test"); var target = versions.create(definition());
        var principal = (PlayerPrincipal) actor.getPrincipal();
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?", principal.authSessionId()); var before = snapshot();
        assertThatThrownBy(() -> activate(actor, target, 0)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void disabledActivationPreservesFirstOrReplacementStateWithoutReachingAudit(boolean replacing) throws Exception {
        var actor = admin("root@example.test"); var target = versions.create(definition());
        if (replacing) seedActivation(versions.create(definition()));
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_activation_audit_test CHECK "
                + "(action <> 'GAME_RULE_ACTIVATED' OR target_id <> '" + target + "')");
        try {
            assertThatThrownBy(() -> activate(actor, target, replacing ? 1 : 0)).isInstanceOfSatisfying(AppException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.GAME_RULE_MUTATION_DISABLED));
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_activation_audit_test"); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate-mode", "unsupported-mode", "missing-target", "partial-state", "negative-revision", "delete-active-rule"})
    void activationSqlConstraintsRejectInvalidStateAndPreserveAllRows(String scenario) throws Exception {
        var actor = admin("root@example.test"); var target = versions.create(definition()); seedActivation(target);
        var before = snapshot();
        assertThatThrownBy(() -> {
            switch (scenario) {
                case "duplicate-mode" -> jdbc.update("INSERT INTO game_rule_activations(mode) VALUES ('CHALLENGE')");
                case "unsupported-mode" -> jdbc.update("UPDATE game_rule_activations SET mode='UNKNOWN'");
                case "missing-target" -> jdbc.update("UPDATE game_rule_activations SET rule_set_id=?", UUID.fromString("00000000-0000-0000-0000-000000000001"));
                case "partial-state" -> jdbc.update("UPDATE game_rule_activations SET activated_at=NULL");
                case "negative-revision" -> jdbc.update("UPDATE game_rule_activations SET revision=-1");
                case "delete-active-rule" -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    jdbc.update("DELETE FROM game_rule_levels WHERE rule_set_id=?", target);
                    jdbc.update("DELETE FROM game_rule_tiers WHERE rule_set_id=?", target);
                    jdbc.update("DELETE FROM game_rule_sets WHERE id=?", target);
                });
                default -> throw new AssertionError(scenario);
            }
        }).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void twoAdminsCannotMutateEvenWithPreloadedStateAndAnActivationLock(boolean replacing) throws Exception {
        var actorA = admin("first@example.test"); var actorB = admin("second@example.test");
        var targetA = versions.create(definition()); var targetB = versions.create(definition());
        if (replacing) seedActivation(versions.create(definition()));
        long expected = replacing ? 1 : 0; var before = snapshot();
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(3);
        try {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                entities.find(GameRuleActivation.class, GameMode.CHALLENGE, LockModeType.PESSIMISTIC_WRITE);
                locked.countDown(); waitFor(release);
            }));
            waitFor(locked);
            var first = executor.submit(() -> contend(actorA, targetA, expected));
            var second = executor.submit(() -> contend(actorB, targetB, expected));
            // Disabled writes finish without waiting for the activation lock or changing its revision.
            var results = List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
            assertThat(results).allSatisfy(result -> {
                assertThat(result.response()).isNull();
                assertThat(result.error()).isEqualTo(ErrorCode.GAME_RULE_MUTATION_DISABLED);
            });
            assertThat(snapshot()).isEqualTo(before);
            release.countDown(); holder.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private Outcome contend(Authentication actor, UUID target, long expected) {
        try {
            return new Outcome(as(actor, () -> new TransactionTemplate(transactions).execute(tx -> {
                // Preload the old revision before the service's fresh locking lookup.
                assertThat(entities.find(GameRuleActivation.class, GameMode.CHALLENGE).getRevision()).isEqualTo(expected);
                return administration.activate((PlayerPrincipal) actor.getPrincipal(), GameMode.CHALLENGE, target, expected);
            })), null);
        } catch (AppException error) { return new Outcome(null, error.getErrorCode()); }
    }

    private record Outcome(GameRuleActivationResponse response, ErrorCode error) {}
    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
