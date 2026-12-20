package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.response.AdvisorResponse;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.enums.ErrorCode;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdvisorAdministrationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private AdvisorAdministrationService administration;
    private final List<UUID> created = new ArrayList<>();

    @AfterEach
    void clearOwnedFixturesAndAuthentication() {
        SecurityContextHolder.clearContext();
        for (UUID id : created) jdbc.update("DELETE FROM advisors WHERE id=?", id);
    }

    private PlayerPrincipal admin() throws Exception {
        bootstrap.bootstrap("advisor-root@example.test", PASSWORD, "Administrator");
        var login = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of(
                "email", "advisor-root@example.test", "password", PASSWORD)))).andExpect(status().isOk()).andReturn();
        var jwt = decoder.decode(data(login).get("accessToken").asString());
        var authentication = new PlayerPrincipalConverter(Clock.fixed(NOW, ZoneOffset.UTC)).convert(jwt);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal) authentication.getPrincipal();
    }

    private AdvisorResponse create(PlayerPrincipal actor, String name) {
        var result = administration.create(actor, name);
        created.add(result.advisorId());
        return result;
    }

    @Test
    void createsReadsStablePagesAndChangesStateWithPersistedRevisionsAndSafeAudit() throws Exception {
        var actor = admin();
        var first = create(actor, "  First character  ");
        var second = create(actor, "Second character");
        assertThat(first.advisorId().version()).isEqualTo(7);
        assertThat(first.advisorId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(first.displayName()).isEqualTo("First character");
        var expected = jdbc.queryForList("SELECT id FROM advisors ORDER BY created_at DESC,id DESC", UUID.class);
        var page0 = administration.list(actor, 0, 1);
        var page1 = administration.list(actor, 1, 1);
        assertThat(List.of(page0.content().getFirst().advisorId(), page1.content().getFirst().advisorId())).isEqualTo(expected);
        assertThat(page0.totalElements()).isEqualTo(2);
        assertThat(page0.totalPages()).isEqualTo(2);
        assertThat(administration.list(actor, 2, 1).content()).isEmpty();
        assertThat(administration.get(actor, second.advisorId())).isEqualTo(second);
        var beforeNoop = snapshot();
        assertThat(administration.changeEnabled(actor, first.advisorId(), true, 0L)).isEqualTo(first);
        assertThat(snapshot()).isEqualTo(beforeNoop);
        var disabled = administration.changeEnabled(actor, first.advisorId(), false, 0L);
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.revision()).isEqualTo(1);
        assertThat(disabled.createdAt()).isEqualTo(first.createdAt());
        var beforeStale = snapshot();
        assertThatThrownBy(() -> administration.changeEnabled(actor, first.advisorId(), false, 0L))
                .isInstanceOfSatisfying(AppException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION));
        assertThat(snapshot()).isEqualTo(beforeStale);
        var enabled = administration.changeEnabled(actor, first.advisorId(), true, 1L);
        assertThat(enabled.enabled()).isTrue();
        assertThat(enabled.revision()).isEqualTo(2);
        assertThat(administration.get(actor, first.advisorId())).isEqualTo(enabled);
        var audits = jdbc.queryForList("SELECT * FROM admin_audit_logs WHERE action LIKE 'ADVISOR_%'");
        assertThat(audits).hasSize(4).allSatisfy(audit -> {
            assertThat(audit.get("ACTOR_ID")).isEqualTo(actor.playerId().toString());
            assertThat(((UUID) audit.get("ID")).version()).isEqualTo(7);
            assertThat(((OffsetDateTime) audit.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
            assertThat(audit.get("SUMMARY")).isIn("Created advisor", "Advisor enabled=false", "Advisor enabled=true");
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM advisor_responses", Integer.class)).isZero();
    }

    @Test
    void allMethodsRequireAdminAuthorityRegardlessOfPrincipalArgument() throws Exception {
        var actor = admin();
        var target = create(actor, "Character");
        var calls = List.<Runnable>of(() -> administration.create(actor, "Other"),
                () -> administration.get(actor, target.advisorId()), () -> administration.list(actor, 0, 20),
                () -> administration.changeEnabled(actor, target.advisorId(), false, 0L));
        var before = snapshot();
        SecurityContextHolder.clearContext();
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOf(AuthenticationCredentialsNotFoundException.class));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOf(AccessDeniedException.class));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"locked", "demoted", "revoked"})
    void persistedAdminIneligibilityRejectsReadsAndMutationsWithOldAdminToken(String scenario) throws Exception {
        var actor = admin(); var target = create(actor, "Character");
        switch (scenario) {
            case "locked" -> jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", actor.accountId());
            case "demoted" -> jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?", actor.accountId());
            case "revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?", actor.authSessionId());
            default -> throw new AssertionError(scenario);
        }
        var before = snapshot();
        var calls = List.<Runnable>of(() -> administration.create(actor, "Other"),
                () -> administration.get(actor, target.advisorId()), () -> administration.list(actor, 0, 20),
                () -> administration.changeEnabled(actor, target.advisorId(), false, 0L));
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN)));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void auditFailureRollsBackCharacterCreationOrStateAndRevision(boolean mutate) throws Exception {
        var actor = admin();
        var target = mutate ? create(actor, "Character") : null;
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_advisor_audit_test CHECK (action <> '"
                + (mutate ? "ADVISOR_ENABLED_CHANGED" : "ADVISOR_CREATED") + "')");
        try {
            assertThatThrownBy(() -> {
                if (mutate) administration.changeEnabled(actor, target.advisorId(), false, 0L);
                else administration.create(actor, "Must roll back");
            }).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_advisor_audit_test"); }
    }

    @Test
    void refreshAfterObservedAdvisorLockWaitRejectsPreviouslyManagedStaleRevision() throws Exception {
        var actor = admin(); var target = create(actor, "Character");
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var executor = Executors.newSingleThreadExecutor();
        var contender = new AtomicReference<Future<AppException>>();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var held = entities.find(Advisor.class, target.advisorId(), LockModeType.PESSIMISTIC_WRITE);
                held.changeEnabled(false, NOW);
                entities.flush();
                contender.set(executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    try {
                        return catchThrowableOfType(AppException.class, () -> new TransactionTemplate(transactions).executeWithoutResult(inner -> {
                            var stale = entities.find(Advisor.class, target.advisorId());
                            assertThat(stale.isEnabled()).isTrue();
                            assertThat(stale.getRevision()).isZero();
                            administration.changeEnabled(actor, target.advisorId(), false, 0L);
                        }));
                    } finally { SecurityContextHolder.clearContext(); }
                }));
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10))
                        .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                                .isGreaterThanOrEqualTo(1));
            });
            assertThat(contender.get().get(5, TimeUnit.SECONDS).getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
            var stored = administration.get(actor, target.advisorId());
            assertThat(stored.enabled()).isFalse();
            assertThat(stored.revision()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='ADVISOR_ENABLED_CHANGED'", Integer.class)).isZero();
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
