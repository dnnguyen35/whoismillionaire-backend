package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.QuestionReportMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.QuestionReportRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import com.whoisthegambleking.backend.support.QuestionReportFixtures;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Shared offline context: SQL pagination, generated DTO privacy, actual service locks/audit/rollback. */
class QuestionReportModerationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private QuestionReportQueryService query;
    @Autowired private QuestionReportModerationService moderation;
    @Autowired private QuestionReportRepository reports;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private QuestionVersionRepository versions;
    @Autowired private QuestionReportMapper mapper;
    @Autowired private AdminAuditLogRepository audits;
    @Autowired private GuestUpgradeAuthenticationService upgrades;
    private QuestionReportFixtures fixture;
    private PlayerPrincipal owner;
    private PlayerPrincipal admin;
    private PlayerPrincipal secondAdmin;
    private UUID first;
    private UUID second;
    private UUID foreign;
    private final List<UUID> extraGames = new ArrayList<>();
    private final List<UUID> extraPlayers = new ArrayList<>();

    @BeforeEach void fixtures() {
        fixture = QuestionReportFixtures.seed(jdbc);
        var base = NOW.minusSeconds(60).atOffset(ZoneOffset.UTC);
        jdbc.update("UPDATE players SET created_at=?,updated_at=? WHERE id IN (?,?)", base, base, fixture.player(), fixture.otherPlayer());
        jdbc.update("UPDATE question_versions SET created_at=? WHERE question_id=?", base, fixture.question());
        jdbc.update("UPDATE question_versions SET question_text='Current replacement',correct_answer='D',explanation='New current explanation' WHERE id=?", fixture.replacementVersion());
        jdbc.update("UPDATE questions SET created_at=?,updated_at=?,status='DISABLED' WHERE id=?", base, base, fixture.question());
        jdbc.update("UPDATE game_rule_sets SET created_at=? WHERE id=?", base, fixture.rule());
        jdbc.update("UPDATE game_sessions SET created_at=? WHERE id IN (?,?)", base, fixture.game(), fixture.otherGame());
        jdbc.update("""
                UPDATE game_presentation_commands SET presented_at=?,presentation_expires_at=?,
                    answer_started_at=CASE WHEN action='START_ANSWERING' THEN ? ELSE NULL END,
                    expires_at=CASE WHEN action='START_ANSWERING' THEN ? ELSE NULL END,
                    recorded_at=CASE WHEN action='START_ANSWERING' THEN ? ELSE ? END WHERE session_id=?
                """, base, base.plusSeconds(10), base.plusSeconds(1), base.plusSeconds(31), base.plusSeconds(1), base, fixture.game());
        owner = actor(fixture.player(), false);
        admin = actor(fixture.otherPlayer(), true);
        UUID extra = new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Second administrator", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
            entities.persist(player); return player.getId();
        });
        extraPlayers.add(extra); secondAdmin = actor(extra, true);
        first = insertReport(owner.playerId(), fixture.game(), fixture.version(), fixture.opening());
        UUID game = newRun(owner.playerId(), fixture.replacementVersion());
        second = insertReport(owner.playerId(), game, fixture.replacementVersion(), opening(game));
        foreign = insertReport(admin.playerId(), fixture.otherGame(), fixture.version(), opening(fixture.otherGame()));
        authenticate(admin);
    }

    private PlayerPrincipal actor(UUID playerId, boolean administrator) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = entities.find(Player.class, playerId); Account account = null;
            if (administrator) {
                account = new Account(QuestionReportFixtures.id() + "@review.test", "fixture-hash", AccountRole.ADMIN, NOW.minusSeconds(30));
                entities.persist(account); player.linkAccount(account, NOW.minusSeconds(30));
            }
            var kind = administrator ? PrincipalType.ACCOUNT : PrincipalType.GUEST;
            var family = new AuthSession(player, kind, NOW.minusSeconds(30), NOW.plusSeconds(60)); entities.persist(family);
            return new PlayerPrincipal(playerId, kind, account == null ? null : account.getId(), family.getId(), administrator ? AccountRole.ADMIN : null);
        });
    }
    private UUID newRun(UUID player, UUID version) {
        UUID id = QuestionReportFixtures.id(); extraGames.add(id);
        jdbc.update("INSERT INTO game_sessions(id,player_id,rule_set_id,mode,timer_enabled,create_request_id,created_at) VALUES (?,?,?,'CHALLENGE',FALSE,?,?)",
                id, player, fixture.rule(), QuestionReportFixtures.id(), NOW.minusSeconds(10).atOffset(ZoneOffset.UTC));
        jdbc.update("INSERT INTO game_session_questions(id,session_id,question_number,question_id,question_version_id) VALUES (?,?,1,?,?)",
                QuestionReportFixtures.id(), id, fixture.question(), version);
        return id;
    }
    private UUID opening(UUID game) {
        UUID id = QuestionReportFixtures.id();
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,presented_at,presentation_expires_at,recorded_at)
                VALUES (?,?,?,'OPEN_QUESTION',1,'PRESENTING',?,?,?)
                """, id, game, QuestionReportFixtures.id(), NOW.minusSeconds(10).atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC), NOW.minusSeconds(10).atOffset(ZoneOffset.UTC));
        return id;
    }
    private UUID insertReport(UUID player, UUID game, UUID version, UUID opening) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var report = new QuestionReport(player, game, 1, version, opening, QuestionReportFixtures.id(), "Reporter wording", NOW.minusSeconds(5));
            reports.insert(report); reports.flush(); return report.getId();
        });
    }

    @AfterEach void cleanup() {
        SecurityContextHolder.clearContext();
        if (fixture == null) return;
        for (UUID id : java.util.Arrays.asList(first, second, foreign)) {
            if (id != null) jdbc.update("DELETE FROM admin_audit_logs WHERE action='QUESTION_REPORT_REVIEWED' AND target_id=?", id.toString());
        }
        jdbc.update("DELETE FROM question_reports WHERE player_id IN (?,?)", fixture.player(), fixture.otherPlayer());
        var players = new ArrayList<>(List.of(fixture.player(), fixture.otherPlayer())); players.addAll(extraPlayers);
        var accounts = new ArrayList<UUID>();
        for (UUID player : players) {
            accounts.addAll(jdbc.queryForList("SELECT account_id FROM players WHERE id=? AND account_id IS NOT NULL", UUID.class, player));
            jdbc.update("DELETE FROM refresh_tokens WHERE family_id IN (SELECT id FROM auth_sessions WHERE player_id=?)", player);
            jdbc.update("DELETE FROM auth_sessions WHERE player_id=?", player);
        }
        for (UUID game : extraGames) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", game);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", game);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", game);
        }
        fixture.remove(jdbc);
        for (UUID player : extraPlayers) jdbc.update("DELETE FROM players WHERE id=?", player);
        for (UUID account : accounts) jdbc.update("DELETE FROM accounts WHERE id=?", account);
    }

    private void authenticate(PlayerPrincipal principal) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        SecurityContextHolder.setContext(context);
    }
    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    @Test void ownerReadsAreScopedSafeAndPureWhileAdminGetsExactHistoricalContent() {
        var before = snapshot(); var own = query.getOwned(owner, first);
        var data = json.readTree(json.writeValueAsString(own));
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("id", "sessionId", "questionNumber", "description", "status", "createdAt", "reviewedAt");
        error(() -> query.getOwned(owner, foreign), ErrorCode.QUESTION_REPORT_NOT_FOUND);
        error(() -> query.getOwned(owner, QuestionReportFixtures.id()), ErrorCode.QUESTION_REPORT_NOT_FOUND);
        var detail = query.getAdmin(admin, first);
        assertThat(detail.questionVersionId()).isEqualTo(fixture.version()); assertThat(detail.question().version()).isEqualTo(1);
        assertThat(detail.question().question()).isEqualTo("Saved version"); assertThat(detail.question().correctAnswer()).isEqualTo("B");
        assertThat(detail.question().explanation()).isEqualTo("Private explanation"); assertThat(detail.question().options()).hasSize(4);
        var adminJson = json.readTree(json.writeValueAsString(detail));
        assertThat(adminJson.propertyNames()).containsExactlyInAnyOrder("id", "playerId", "sessionId", "questionNumber", "questionVersionId", "status", "createdAt", "reviewedAt", "revision", "description", "reviewNote", "reviewerPlayerId", "question");
        assertThat(adminJson.get("question").propertyNames()).containsExactlyInAnyOrder("sourceId", "version", "question", "options", "correctAnswer", "explanation");
        assertThat(adminJson.toString()).doesNotContain("email", "requestId", "encounterCommandId", "password", "credential");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void filteredPagesHaveStableTiesCountsAndEmptyTailForOwnersAndAdmins() {
        var expected = jdbc.queryForList("SELECT id FROM question_reports WHERE player_id=? ORDER BY created_at DESC,id DESC", UUID.class, owner.playerId());
        var all = query.listOwned(owner, null, null, null);
        assertThat(all.content()).extracting(row -> row.id()).containsExactlyElementsOf(expected);
        assertThat(all.page()).isZero(); assertThat(all.size()).isEqualTo(20); assertThat(all.totalElements()).isEqualTo(2);
        assertThat(query.listOwned(owner, null, 1, 1).content().getFirst().id()).isEqualTo(expected.get(1));
        var tail = query.listOwned(owner, null, 2, 1); assertThat(tail.content()).isEmpty(); assertThat(tail.totalElements()).isEqualTo(2);
        assertThat(query.listOwned(owner, null, 10000, 100).totalElements()).isEqualTo(2);
        assertThat(query.listOwned(owner, QuestionReportStatus.RESOLVED, null, null).content()).isEmpty();
        var adminAll = query.listAdmin(admin, null, null, null, null, null);
        assertThat(adminAll.totalElements()).isEqualTo(3); assertThat(adminAll.content()).hasSize(3);
        var adminTail = query.listAdmin(admin, null, null, null, 3, 1);
        assertThat(adminTail.content()).isEmpty(); assertThat(adminTail.totalElements()).isEqualTo(3);
        var byVersion = query.listAdmin(admin, QuestionReportStatus.OPEN, null, fixture.version(), null, null);
        assertThat(byVersion.totalElements()).isEqualTo(2);
        assertThat(byVersion.content()).extracting(row -> row.id()).containsExactlyInAnyOrder(first, foreign);
        var byPlayer = query.listAdmin(admin, null, owner.playerId(), fixture.replacementVersion(), 0, 1);
        assertThat(byPlayer.totalElements()).isEqualTo(1); assertThat(byPlayer.content().getFirst().id()).isEqualTo(second);
        var combined = query.listAdmin(admin, QuestionReportStatus.DISMISSED, owner.playerId(), fixture.version(), null, null);
        assertThat(combined.totalElements()).isZero(); assertThat(combined.content()).isEmpty();
        var safe = json.readTree(json.writeValueAsString(byVersion.content().getFirst()));
        assertThat(safe.propertyNames()).containsExactlyInAnyOrder("id", "playerId", "sessionId", "questionNumber", "questionVersionId", "status", "createdAt", "reviewedAt", "revision");
    }

    @ParameterizedTest @ValueSource(strings = {"RESOLVED", "DISMISSED"})
    void reviewCommitsOnlyReportAndSafeAuditAndNeverClosesOtherReports(String state) {
        var before = snapshot(); var result = moderation.review(admin, first, QuestionReportStatus.valueOf(state), 0L, "  Private answer note  ");
        assertThat(result.status()).isEqualTo(QuestionReportStatus.valueOf(state)); assertThat(result.revision()).isEqualTo(1);
        assertThat(result.reviewNote()).isEqualTo("Private answer note"); assertThat(result.reviewedAt()).isEqualTo(NOW);
        assertThat(result.reviewerPlayerId()).isEqualTo(admin.playerId());
        var own = query.getOwned(owner, first); assertThat(own.status()).isEqualTo(QuestionReportStatus.valueOf(state));
        assertThat(json.writeValueAsString(own)).doesNotContain("Private answer note", "correctAnswer", "explanation", "reviewerPlayerId");
        assertThat(query.getOwned(owner, second).status()).isEqualTo(QuestionReportStatus.OPEN);
        assertThat(query.getAdmin(admin, foreign).status()).isEqualTo(QuestionReportStatus.OPEN);
        assertThat(query.listOwned(owner, QuestionReportStatus.valueOf(state), 0, 20).totalElements()).isEqualTo(1);
        var audit = jdbc.queryForMap("SELECT * FROM admin_audit_logs WHERE action='QUESTION_REPORT_REVIEWED' AND target_id=?", first.toString());
        assertThat(audit.get("SUMMARY")).isEqualTo("OPEN -> " + state);
        assertThat(audit.get("ACTOR_ID")).isEqualTo(admin.playerId().toString()); assertThat(((UUID) audit.get("ID")).version()).isEqualTo(7);
        assertThat(audit.toString()).doesNotContain("Private answer note", "Reporter wording", "Saved version");
        var after = snapshot(); before.forEach((table, rows) -> {
            if (!List.of("QUESTION_REPORTS", "ADMIN_AUDIT_LOGS").contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        error(() -> moderation.review(admin, first, QuestionReportStatus.valueOf(state), 0L, "Same"), ErrorCode.CONCURRENT_MODIFICATION);
        error(() -> moderation.review(admin, first, QuestionReportStatus.valueOf(state), 1L, "Same"), ErrorCode.QUESTION_REPORT_STATE_CONFLICT);
        error(() -> moderation.review(admin, first, QuestionReportStatus.OPEN, 1L, "Reopen"), ErrorCode.QUESTION_REPORT_STATE_CONFLICT);
        assertThat(snapshot()).isEqualTo(after);
    }

    @Test void detailsRefreshReportPreloadedBeforeAnotherTransactionCommittedReview() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var stale = entities.find(QuestionReport.class, first);
            var separate = new TransactionTemplate(transactions); separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            separate.executeWithoutResult(other -> moderation.review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note"));
            assertThat(stale.getStatus()).isEqualTo(QuestionReportStatus.OPEN);
            assertThat(query.getOwned(owner, first).status()).isEqualTo(QuestionReportStatus.RESOLVED);
            assertThat(query.getAdmin(admin, first).revision()).isEqualTo(1);
        });
    }

    @Test void auditFailureRollsBackReviewAndRevisionThenRetrySucceeds() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT test_report_audit_reject CHECK (action <> 'QUESTION_REPORT_REVIEWED')");
        try {
            assertThatThrownBy(() -> moderation.review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT test_report_audit_reject"); }
        assertThat(moderation.review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note").revision()).isEqualTo(1);
    }

    private QuestionReportModerationService custom(Clock clock) {
        return new QuestionReportModerationService(identities, families, credentials, reports, versions, mapper, clock, audits);
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "backward"})
    void postFlushClockFailureRollsBackReportAndAudit(String reason) {
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW, reason.equals("expiry") ? NOW.plusSeconds(60) : NOW.minusNanos(1));
        var before = snapshot();
        error(() -> new TransactionTemplate(transactions).execute(tx -> custom(clock).review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note")),
                reason.equals("expiry") ? ErrorCode.UNAUTHENTICATED : ErrorCode.INTERNAL_ERROR);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void callerRollbackRestoresReportAndAudit() {
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(moderation.review(admin, first, QuestionReportStatus.DISMISSED, 0L, "Private note").revision()).isEqualTo(1);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void methodSecurityRejectsMissingAuthenticationBeforeAdminQueryAndReview() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> query.getAdmin(admin, first)).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThatThrownBy(() -> moderation.review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note"))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test void guestUpgradeKeepsOwnedReadIdentityAndRejectsOldGuest() {
        var registered = upgrades.upgrade(owner, "reader@review.test", PASSWORD);
        var account = jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, owner.playerId());
        var current = new PlayerPrincipal(owner.playerId(), PrincipalType.ACCOUNT, account, registered.authSessionId(), AccountRole.PLAYER);
        assertThat(query.getOwned(current, first).id()).isEqualTo(first);
        assertThat(query.listOwned(current, null, null, null).totalElements()).isEqualTo(2);
        error(() -> query.getOwned(owner, first), ErrorCode.FORBIDDEN);
        error(() -> query.getAdmin(current, first), ErrorCode.FORBIDDEN);
    }

    @ParameterizedTest @ValueSource(strings = {"demoted", "locked", "revoked"})
    void freshAdminAuthorizationAfterObservedPlayerWaitDeniesReadAndReview(String reason) throws Exception {
        observedWait(() -> {
            entities.find(Player.class, admin.playerId(), LockModeType.PESSIMISTIC_WRITE);
            if (reason.equals("demoted")) jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?", admin.accountId());
            if (reason.equals("locked")) jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", admin.accountId());
            if (reason.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), admin.authSessionId());
        }, () -> {
            authenticate(admin);
            try { error(() -> moderation.review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note"), reason.equals("revoked") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN); }
            finally { SecurityContextHolder.clearContext(); }
        }, () -> {});
        error(() -> query.getAdmin(admin, first), reason.equals("revoked") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        assertThat(jdbc.queryForObject("SELECT revision FROM question_reports WHERE id=?", Long.class, first)).isZero();
        assertThat(jdbc.queryForList("SELECT * FROM admin_audit_logs WHERE action='QUESTION_REPORT_REVIEWED'")).isEmpty();
    }

    @Test void expiryDuringReportLockWaitDeniesReviewWithoutAudit() throws Exception {
        var time = new AtomicReference<>(NOW); var clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> time.get());
        var before = snapshot();
        observedWait(() -> jdbc.queryForList("SELECT id FROM question_reports WHERE id=? FOR UPDATE", first),
                () -> error(() -> new TransactionTemplate(transactions).execute(tx -> custom(clock).review(admin, first, QuestionReportStatus.RESOLVED, 0L, "Private note")), ErrorCode.UNAUTHENTICATED),
                () -> time.set(NOW.plusSeconds(60)));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void differentAdminsContendingForSameReportCommitExactlyOneReviewAndAudit() throws Exception {
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var executor = Executors.newFixedThreadPool(3);
        try {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                jdbc.queryForList("SELECT id FROM question_reports WHERE id=? FOR UPDATE", first); locked.countDown(); waitFor(release);
            }));
            waitFor(locked);
            Callable<String> left = () -> reviewAs(admin, QuestionReportStatus.RESOLVED);
            Callable<String> right = () -> reviewAs(secondAdmin, QuestionReportStatus.DISMISSED);
            var one = executor.submit(left); var two = executor.submit(right);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isGreaterThanOrEqualTo(2));
            release.countDown(); holder.get(5, TimeUnit.SECONDS);
            assertThat(List.of(one.get(5, TimeUnit.SECONDS), two.get(5, TimeUnit.SECONDS)))
                    .contains("CONCURRENT_MODIFICATION").anyMatch(value -> value.equals("RESOLVED") || value.equals("DISMISSED"));
            assertThat(query.getAdmin(admin, first).revision()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='QUESTION_REPORT_REVIEWED'", Integer.class)).isEqualTo(1);
        } finally { release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }
    private String reviewAs(PlayerPrincipal principal, QuestionReportStatus target) {
        authenticate(principal);
        try { return moderation.review(principal, first, target, 0L, "Private note").status().name(); }
        catch (AppException failure) { return failure.getErrorCode().name(); }
        finally { SecurityContextHolder.clearContext(); }
    }

    private void observedWait(Runnable holder, Runnable reader, Runnable beforeRelease) throws Exception {
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var executor = Executors.newFixedThreadPool(2);
        try {
            var writing = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> { holder.run(); locked.countDown(); waitFor(release); }));
            waitFor(locked); var reading = executor.submit(reader);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            beforeRelease.run(); release.countDown(); writing.get(5, TimeUnit.SECONDS); reading.get(5, TimeUnit.SECONDS);
        } finally { release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }
    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
