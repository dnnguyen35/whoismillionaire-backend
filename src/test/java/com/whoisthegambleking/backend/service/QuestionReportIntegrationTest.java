package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.QuestionReportRepository;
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
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

/** Service proxy/real offline H2 boundaries; custom clocks run in explicit caller transactions. */
class QuestionReportIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private QuestionReportService service;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameSessionRepository games;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private QuestionReportRepository reports;
    @Autowired private GuestUpgradeAuthenticationService upgrades;
    private QuestionReportFixtures fixture;
    private final List<UUID> accountIds = new ArrayList<>();
    private PlayerPrincipal owner;
    private UUID request;

    @BeforeEach void fixtures() {
        fixture = QuestionReportFixtures.seed(jdbc); request = QuestionReportFixtures.id();
        var base = NOW.minusSeconds(60).atOffset(ZoneOffset.UTC);
        // Reuse the shared context's fixed Clock rather than create another Spring context.
        jdbc.update("UPDATE players SET created_at=?,updated_at=? WHERE id IN (?,?)", base, base, fixture.player(), fixture.otherPlayer());
        jdbc.update("UPDATE questions SET created_at=?,updated_at=? WHERE id=?", base, base, fixture.question());
        jdbc.update("UPDATE question_versions SET created_at=? WHERE question_id=?", base, fixture.question());
        jdbc.update("UPDATE game_rule_sets SET created_at=? WHERE id=?", base, fixture.rule());
        jdbc.update("UPDATE game_sessions SET created_at=? WHERE id IN (?,?)", base, fixture.game(), fixture.otherGame());
        jdbc.update("""
                UPDATE game_presentation_commands SET presented_at=?,presentation_expires_at=?,
                    answer_started_at=CASE WHEN action='START_ANSWERING' THEN ? ELSE NULL END,
                    expires_at=CASE WHEN action='START_ANSWERING' THEN ? ELSE NULL END,
                    recorded_at=CASE WHEN action='START_ANSWERING' THEN ? ELSE ? END WHERE session_id=?
                """, base, base.plusSeconds(10), base.plusSeconds(1), base.plusSeconds(31), base.plusSeconds(1), base, fixture.game());
        jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',active_player_id=player_id,current_question_number=1,
                    presented_at=?,presentation_expires_at=? WHERE id=?
                """, base, base.plusSeconds(10), fixture.game());
        owner = actor("GUEST");
    }

    private PlayerPrincipal actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = entities.find(Player.class, fixture.player());
            Account account = null;
            if (!role.equals("GUEST")) {
                account = new Account(QuestionReportFixtures.id() + "@report.test", "fixture-hash", AccountRole.valueOf(role), NOW.minusSeconds(30));
                entities.persist(account); accountIds.add(account.getId()); player.linkAccount(account, NOW.minusSeconds(30));
            }
            var kind = account == null ? PrincipalType.GUEST : PrincipalType.ACCOUNT;
            var family = new AuthSession(player, kind, NOW.minusSeconds(30), NOW.plusSeconds(60)); entities.persist(family);
            return new PlayerPrincipal(player.getId(), kind, account == null ? null : account.getId(), family.getId(), account == null ? null : account.getRole());
        });
    }

    @AfterEach void cleanup() {
        if (fixture == null) return;
        accountIds.addAll(jdbc.queryForList("SELECT account_id FROM players WHERE id=? AND account_id IS NOT NULL", UUID.class, fixture.player()));
        jdbc.update("DELETE FROM refresh_tokens WHERE family_id IN (SELECT id FROM auth_sessions WHERE player_id=?)", fixture.player());
        jdbc.update("DELETE FROM auth_sessions WHERE player_id=?", fixture.player());
        jdbc.update("""
                UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                    presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                    last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id IN (?,?)
                """, fixture.game(), fixture.otherGame());
        fixture.remove(jdbc);
        for (UUID account : accountIds) jdbc.update("DELETE FROM accounts WHERE id=?", account);
    }

    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }
    private QuestionReportService custom(Clock clock) {
        return new QuestionReportService(identities, families, credentials, games, commands, reports, clock);
    }
    private QuestionReportService.Submission submit() { return service.submit(owner, fixture.game(), request, 1, "Check wording"); }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void rolesSubmitFrozenVersionWithoutReconcilingExpiredPresentationOrChangingAnyOtherTable(String role) {
        if (!role.equals("GUEST")) owner = actor(role);
        // Reporting remains valid after catalog changes, and request IDs are separate from game commands.
        jdbc.update("UPDATE questions SET status='DISABLED' WHERE id=?", fixture.question());
        if (role.equals("GUEST")) request = jdbc.queryForObject("SELECT request_id FROM game_presentation_commands WHERE id=?", UUID.class, fixture.opening());
        var before = snapshot(); var result = submit();
        assertThat(result.created()).isTrue(); assertThat(result.report().getQuestionVersionId()).isEqualTo(fixture.version());
        assertThat(result.report().getCreatedAt()).isEqualTo(NOW); assertThat(result.report().getId().version()).isEqualTo(7);
        assertThat(result.report().getDescription()).isEqualTo("Check wording");
        assertThat(result.report().getStatus()).isEqualTo(QuestionReportStatus.OPEN);
        assertThat(result.report().getPlayerId()).isEqualTo(owner.playerId());
        var after = snapshot(); before.forEach((table, rows) -> {
            if (!table.equals("QUESTION_REPORTS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        assertThat(after.get("QUESTION_REPORTS")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, fixture.game())).isEqualTo("PRESENTING");
    }

    @Test void untimedAbandonedRunRemainsReportableWithoutChangingItsSavedTimingAndResult() {
        jdbc.update("UPDATE game_sessions SET timer_enabled=FALSE,phase='FINISHED',result='ABANDONED',active_player_id=NULL,finished_at=? WHERE id=?",
                NOW.minusSeconds(55).atOffset(ZoneOffset.UTC), fixture.game());
        var before = jdbc.queryForList("SELECT * FROM game_sessions");
        assertThat(submit().created()).isTrue();
        assertThat(jdbc.queryForList("SELECT * FROM game_sessions")).isEqualTo(before);
    }

    @Test void foreignGameAndUnopenedBindingAreDeniedBeforeAnyReplayLookup() {
        submit(); var before = snapshot();
        error(() -> service.submit(owner, fixture.otherGame(), request, 1, "Check wording"), ErrorCode.GAME_SESSION_NOT_FOUND);
        error(() -> service.submit(owner, fixture.game(), request, 2, "Check wording"), ErrorCode.QUESTION_NOT_ENCOUNTERED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void replayRefreshesPreloadedModerationAndReturnsCurrentStatusWithoutWrites() {
        UUID id = submit().report().getId();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var stale = entities.find(QuestionReport.class, id);
            jdbc.update("UPDATE question_reports SET status='RESOLVED',revision=1,reviewed_at=?,reviewer_player_id=?,review_note='Private explanation' WHERE id=?",
                    NOW.atOffset(ZoneOffset.UTC), fixture.otherPlayer(), id);
            assertThat(stale.getStatus()).isEqualTo(QuestionReportStatus.OPEN);
            var before = snapshot(); var result = service.submit(owner, fixture.game(), request, 1, "  Check wording  ");
            assertThat(result.created()).isFalse(); assertThat(result.report().getId()).isEqualTo(id);
            assertThat(result.report().getStatus()).isEqualTo(QuestionReportStatus.RESOLVED);
            assertThat(snapshot()).isEqualTo(before);
        });
    }

    private void ownSecondRun() {
        jdbc.update("UPDATE game_sessions SET player_id=? WHERE id=?", owner.playerId(), fixture.otherGame());
        jdbc.update("""
                INSERT INTO game_presentation_commands(id,session_id,request_id,action,question_number,phase,
                    presented_at,presentation_expires_at,recorded_at)
                VALUES (?,?,?,'OPEN_QUESTION',1,'PRESENTING',?,?,?)
                """, QuestionReportFixtures.id(), fixture.otherGame(), QuestionReportFixtures.id(),
                NOW.minusSeconds(10).atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC), NOW.minusSeconds(10).atOffset(ZoneOffset.UTC));
    }

    @Test void duplicateVersionAcrossOwnedRunsAndChangedRequestPayloadDoNotCreateAliases() {
        submit(); ownSecondRun(); var before = snapshot();
        error(() -> service.submit(owner, fixture.otherGame(), QuestionReportFixtures.id(), 1, "Other report"), ErrorCode.QUESTION_ALREADY_REPORTED);
        error(() -> service.submit(owner, fixture.otherGame(), request, 1, "Check wording"), ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void guestUpgradeRetainsReportIdentityAndRevokesOldGuestAccess() {
        UUID id = submit().report().getId(); var guest = owner;
        var upgraded = upgrades.upgrade(owner, "upgrade@report.test", PASSWORD);
        UUID account = jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, owner.playerId());
        owner = new PlayerPrincipal(upgraded.player().playerId(), PrincipalType.ACCOUNT, account, upgraded.authSessionId(), AccountRole.PLAYER);
        assertThat(submit().report().getId()).isEqualTo(id);
        error(() -> service.submit(guest, fixture.game(), request, 1, "Check wording"), ErrorCode.FORBIDDEN);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void concurrentSameRequestReplaysAndDifferentRequestConflictsUnderPlayerLock(boolean sameRequest) throws Exception {
        UUID second = sameRequest ? request : QuestionReportFixtures.id();
        java.util.concurrent.Callable<String> first = () -> outcome(request);
        java.util.concurrent.Callable<String> other = () -> outcome(second);
        var results = contend(owner.playerId(), List.of(first, other));
        assertThat(results).containsExactlyInAnyOrder("CREATED", sameRequest ? "REPLAY" : "QUESTION_ALREADY_REPORTED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM question_reports", Integer.class)).isEqualTo(1);
    }

    private String outcome(UUID requestId) {
        try { return service.submit(owner, fixture.game(), requestId, 1, "Check wording").created() ? "CREATED" : "REPLAY"; }
        catch (AppException failure) { return failure.getErrorCode().name(); }
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "backward"})
    void failureAfterFlushRollsBackTheEntireSubmission(String reason) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, NOW, reason.equals("expiry") ? NOW.plusSeconds(60) : NOW.minusNanos(1));
        var before = snapshot();
        error(() -> new TransactionTemplate(transactions).execute(tx -> custom(clock).submit(owner, fixture.game(), request, 1, "Check wording")),
                reason.equals("expiry") ? ErrorCode.UNAUTHENTICATED : ErrorCode.INTERNAL_ERROR);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(submit().created()).isTrue();
    }

    @Test void callerRollbackAndFailedDatabaseInsertLeaveRequestAvailableForRetry() {
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> { assertThat(submit().created()).isTrue(); tx.setRollbackOnly(); });
        assertThat(snapshot()).isEqualTo(before);
        jdbc.execute("ALTER TABLE question_reports ADD CONSTRAINT test_report_reject CHECK (description <> 'Check wording')");
        try {
            assertThatThrownBy(this::submit).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE question_reports DROP CONSTRAINT test_report_reject"); }
        assertThat(submit().created()).isTrue();
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "expired"})
    void authorizationRefreshesAfterObservedPlayerLockWait(String reason) throws Exception {
        if (reason.equals("locked")) owner = actor("PLAYER");
        var time = new AtomicReference<>(NOW);
        Clock clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> time.get());
        observedWait(() -> {
            entities.find(Player.class, owner.playerId(), LockModeType.PESSIMISTIC_WRITE);
            if (reason.equals("revoked")) jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", NOW.atOffset(ZoneOffset.UTC), owner.authSessionId());
            if (reason.equals("locked")) jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", owner.accountId());
            if (reason.equals("expired")) time.set(NOW.plusSeconds(60));
        }, () -> error(() -> new TransactionTemplate(transactions).execute(tx -> custom(clock).submit(owner, fixture.game(), request, 1, "Check wording")),
                reason.equals("locked") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED));
        assertThat(jdbc.queryForList("SELECT * FROM question_reports")).isEmpty();
    }

    @Test void expiryWhileWaitingForGameLockIsRecheckedBeforeEncounterAndInsert() throws Exception {
        var time = new AtomicReference<>(NOW);
        Clock clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> time.get());
        observedWait(() -> {
            jdbc.queryForList("SELECT id FROM game_sessions WHERE id=? FOR UPDATE", fixture.game());
        }, () -> error(() -> new TransactionTemplate(transactions).execute(tx -> custom(clock).submit(owner, fixture.game(), request, 1, "Check wording")),
                ErrorCode.UNAUTHENTICATED), () -> time.set(NOW.plusSeconds(60)));
        assertThat(jdbc.queryForList("SELECT * FROM question_reports")).isEmpty();
    }

    @Test void expiryWhileWaitingForReplayReportLockCannotReturnPreviouslyCreatedReport() throws Exception {
        UUID id = submit().report().getId(); var before = snapshot();
        var time = new AtomicReference<>(NOW);
        Clock clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> time.get());
        observedWait(() -> jdbc.queryForList("SELECT id FROM question_reports WHERE id=? FOR UPDATE", id),
                () -> error(() -> new TransactionTemplate(transactions).execute(tx -> custom(clock).submit(owner, fixture.game(), request, 1, "Check wording")),
                        ErrorCode.UNAUTHENTICATED), () -> time.set(NOW.plusSeconds(60)));
        assertThat(snapshot()).isEqualTo(before);
    }

    private void observedWait(Runnable holder, Runnable reader) throws Exception { observedWait(holder, reader, () -> {}); }
    private void observedWait(Runnable holder, Runnable reader, Runnable beforeRelease) throws Exception {
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                holder.run(); locked.countDown(); waitFor(release);
            }));
            waitFor(locked); var reading = executor.submit(reader);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            beforeRelease.run(); release.countDown(); writer.get(5, TimeUnit.SECONDS); reading.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
