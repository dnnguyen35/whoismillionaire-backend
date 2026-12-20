package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.AdminStatisticsResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdminStatisticsMapper;
import com.whoisthegambleking.backend.repository.AdminStatisticsRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Shared H2 context: service proxy/security, fresh locks, safe generated mapping and no writes. */
class AdminStatisticsIntegrationTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(1000);
    @Autowired private AdminStatisticsService statistics;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameRuleRepository rules;
    @Autowired private AdminStatisticsRepository aggregates;
    @Autowired private AdminStatisticsMapper mapper;
    @Autowired private GameSessionRepository games;
    private PlayerPrincipal admin;
    private PlayerPrincipal guest;
    private PlayerPrincipal member;
    private UUID rule;
    private UUID emptyRule;
    private long category;
    private long subcategory;
    private long question;
    private UUID version;

    private PlayerPrincipal actor(AccountRole role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Statistics viewer", AvatarCode.AVATAR_01, BASE);
            Account account = null;
            if (role != null) {
                account = new Account(player.getId() + "@statistics-service.test", "private-fixture-hash", role, BASE);
                entities.persist(account); player.linkAccount(account, BASE);
            }
            entities.persist(player);
            var kind = role == null ? PrincipalType.GUEST : PrincipalType.ACCOUNT;
            var family = new AuthSession(player, kind, BASE, NOW.plusSeconds(2 * 86400)); entities.persist(family);
            return new PlayerPrincipal(player.getId(), kind, account == null ? null : account.getId(), family.getId(), role);
        });
    }

    private UUID rule() {
        return new TransactionTemplate(transactions).execute(tx -> {
            var saved = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(100L, true)), 10, 120, true, true, true), BASE);
            entities.persist(saved); return saved.getId();
        });
    }

    @BeforeEach void fixtures() {
        admin = actor(AccountRole.ADMIN); guest = actor(null); member = actor(AccountRole.PLAYER);
        rule = rule(); emptyRule = rule();
        jdbc.update("INSERT INTO categories(code) VALUES ('F40_4_SERVICE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F40_4_SERVICE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        var at = BASE.atOffset(ZoneOffset.UTC);
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES ('F40_4_PRIVATE','ACTIVE',1,?,?)", at, at);
        question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id='F40_4_PRIVATE'", Long.class);
        version = UuidCreator.getTimeOrderedEpoch(BASE);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,1,1,1,?,?,'VN','Private question','A','B','C','D','B','Private explanation','statistics_service',?,?)
                """, version, question, category, subcategory, "a".repeat(64), at);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (var actor : List.of(guest, member)) {
                boolean timed = actor == guest;
                var game = new GameSession(entities.getReference(Player.class, actor.playerId()), entities.getReference(GameRuleSet.class, rule),
                        timed, UuidCreator.getTimeOrderedEpoch(BASE), List.of(new QuestionSelectionCandidate(question, version, 1, 1, subcategory, "statistics_service")), BASE);
                games.insert(game); games.flush();
                game.present(1, BASE, BASE.plusSeconds(10));
                game.startAnswering(BASE.plusSeconds(1), timed ? BASE.plusSeconds(31) : null); games.flush();
            }
        });
        authenticate("ADMIN");
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(admin, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @AfterEach void cleanup() {
        SecurityContextHolder.clearContext();
        // Only this test's games/catalog rows; auth/rule fixtures use the shared support reset.
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                    presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL WHERE rule_set_id=?
                """, rule);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE rule_set_id=?)", rule);
        jdbc.update("DELETE FROM game_sessions WHERE rule_set_id=?", rule);
        jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
        jdbc.update("DELETE FROM questions WHERE id=?", question);
        jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private void error(Runnable action, ErrorCode expected) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(expected);
    }

    @Test void actualProxyReturnsOnlyApprovedMetadataAndCountsWithoutReconcilingOverdueGamesOrWritingAnyTable() {
        var before = snapshot(); var response = statistics.get(admin, null, null);
        assertThat(response.ruleSetId()).isNull(); assertThat(response.generatedAt()).isEqualTo(NOW);
        assertThat(response.timings()).extracting(AdminStatisticsResponse.Timing::timerEnabled).containsExactly(true, false);
        assertThat(response.timings()).allSatisfy(row -> {
            assertThat(row.sessions().created()).isEqualTo(1); assertThat(row.sessions().finished()).isZero();
            assertThat(row.answers().total()).isZero();
        });
        var value = json.readTree(json.writeValueAsString(response));
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("mode", "ruleSetId", "period", "timeZone", "periodStart", "periodEnd", "generatedAt", "timings");
        for (var row : value.get("timings")) {
            assertThat(row.propertyNames()).containsExactlyInAnyOrder("timerEnabled", "sessions", "answers", "lifelines", "reports");
            assertThat(row.get("sessions").propertyNames()).containsExactlyInAnyOrder("created", "finished", "won", "lost", "stopped", "abandoned", "inactivity");
            assertThat(row.get("answers").propertyNames()).containsExactlyInAnyOrder("total", "correct", "wrong", "timeout");
            assertThat(row.get("lifelines").propertyNames()).containsExactlyInAnyOrder("total", "fiftyFifty", "askAudience", "phoneAFriend", "askExperts");
            assertThat(row.get("reports").propertyNames()).containsExactlyInAnyOrder("created", "reviewed", "resolved", "dismissed");
        }
        assertThat(value.toString()).doesNotContain("playerId", "accountId", "sessionId", "questionVersionId", "email", "password", "Private", "credential", "correctAnswer");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void explicitInactiveAndKnownEmptyRulesWorkWithoutAnActivationWhileUnknownScopeReturnsNotFound() {
        var before = snapshot();
        var selected = statistics.get(admin, rule, AdminStatisticsPeriod.DAY);
        assertThat(selected.ruleSetId()).isEqualTo(rule); assertThat(selected.timings().getFirst().sessions().created()).isEqualTo(1);
        var empty = statistics.get(admin, emptyRule, null);
        assertThat(empty.timings()).hasSize(2); assertThat(empty.timings()).allSatisfy(row -> assertThat(row.sessions().created()).isZero());
        error(() -> statistics.get(admin, new UUID(0, 999), null), ErrorCode.GAME_RULE_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER"})
    void methodSecurityRejectsNonAdminAuthoritiesEvenWhenGivenAnAdminPrincipal(String role) {
        authenticate(role); var before = snapshot();
        assertThatThrownBy(() -> statistics.get(admin, null, null)).isInstanceOf(AccessDeniedException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"guest", "demoted", "locked", "revoked", "foreignAccount", "foreignFamily"})
    void staleOrForgedAdminAuthorityCannotBypassCurrentPersistedIdentityAndFamily(String changed) {
        PlayerPrincipal actor = admin; ErrorCode expected = ErrorCode.FORBIDDEN;
        if (changed.equals("guest")) actor = guest;
        if (changed.equals("demoted")) jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?", admin.accountId());
        if (changed.equals("locked")) new TransactionTemplate(transactions).executeWithoutResult(tx -> entities.find(Account.class, admin.accountId()).changeStatus(AccountStatus.LOCKED, NOW));
        if (changed.equals("revoked")) {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> entities.find(AuthSession.class, admin.authSessionId()).revoke(NOW));
            expected = ErrorCode.UNAUTHENTICATED;
        }
        if (changed.equals("foreignAccount")) actor = new PlayerPrincipal(admin.playerId(), PrincipalType.ACCOUNT, member.accountId(), admin.authSessionId(), AccountRole.ADMIN);
        if (changed.equals("foreignFamily")) {
            actor = new PlayerPrincipal(admin.playerId(), PrincipalType.ACCOUNT, admin.accountId(), member.authSessionId(), AccountRole.ADMIN);
            expected = ErrorCode.UNAUTHENTICATED;
        }
        var before = snapshot(); var denied = actor; var code = expected;
        error(() -> statistics.get(denied, null, null), code); assertThat(snapshot()).isEqualTo(before);
    }

    private AdminStatisticsService custom(Clock clock) {
        return new AdminStatisticsService(identities, families, credentials, new AdminStatisticsCriteriaService(clock), rules, aggregates, mapper, clock);
    }

    @ParameterizedTest @ValueSource(strings = {"demoted", "revoked", "expiry", "calendar"})
    void observedIdentityLockWaitRefreshesManagedStateAndCapturesTimeOnlyAfterRelease(String changed) throws Exception {
        var before = snapshot(); var now = new AtomicReference<>(NOW);
        var clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> now.get());
        var service = custom(clock);
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var preloaded = new CountDownLatch(1);
        var holderConnection = new AtomicInteger(); var readerConnection = new AtomicInteger();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                holderConnection.set(jdbc.queryForObject("SELECT SESSION_ID()", Integer.class));
                identities.lock(admin);
                if (changed.equals("demoted")) jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?", admin.accountId());
                if (changed.equals("revoked")) credentials.lockCurrentFamily(admin.authSessionId(), admin.playerId()).orElseThrow().revoke(NOW);
                entities.flush(); locked.countDown();
                try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            var waiting = executor.submit(() -> {
                try {
                    return new TransactionTemplate(transactions).execute(tx -> {
                        readerConnection.set(jdbc.queryForObject("SELECT SESSION_ID()", Integer.class));
                        var stale = entities.find(Player.class, admin.playerId());
                        assertThat(stale.getAccount().getRole()).isEqualTo(AccountRole.ADMIN);
                        assertThat(families.findByIdAndPlayerId(admin.authSessionId(), admin.playerId()).orElseThrow().getRevokedAt()).isNull();
                        preloaded.countDown(); return service.get(admin, null, AdminStatisticsPeriod.DAY);
                    });
                } catch (AppException e) { return e.getErrorCode(); }
            });
            assertThat(preloaded.await(2, TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE SESSION_ID=? AND BLOCKER_ID=?",
                            Integer.class, readerConnection.get(), holderConnection.get())).isEqualTo(1));
            if (changed.equals("expiry")) now.set(NOW.plusSeconds(2 * 86400));
            var midnight = Instant.parse("2026-12-07T17:00:00Z");
            if (changed.equals("calendar")) now.set(midnight);
            release.countDown(); holder.get(5, TimeUnit.SECONDS);
            var observed = waiting.get(5, TimeUnit.SECONDS);
            if (changed.equals("calendar")) {
                assertThat(observed).isInstanceOf(AdminStatisticsResponse.class);
                var response = (AdminStatisticsResponse) observed;
                assertThat(response.generatedAt()).isEqualTo(midnight); assertThat(response.periodStart()).isEqualTo(midnight);
                assertThat(response.periodEnd()).isEqualTo(midnight.plusSeconds(86400));
                assertThat(response.timings()).allSatisfy(row -> assertThat(row.sessions().created()).isZero());
            } else assertThat(observed).isEqualTo(changed.equals("demoted") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        var after = snapshot(); String allowed = changed.equals("demoted") ? "ACCOUNTS" : changed.equals("revoked") ? "AUTH_SESSIONS" : "";
        before.forEach((table, rows) -> { if (!table.equals(allowed)) assertThat(after.get(table)).as(table).isEqualTo(rows); });
    }
}
