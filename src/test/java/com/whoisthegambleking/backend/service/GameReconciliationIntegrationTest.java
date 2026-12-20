package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real lifecycle commits, reload, rollback and observed H2 serialization; no scheduler/HTTP wiring. */
class GameReconciliationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    @Autowired private LoginIdentityRepository players;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameTimingService timing;
    @Autowired private GameScoringService scoring;
    private UUID playerId;
    private UUID ruleId;
    private long category;
    private long subcategory;
    private final List<Long> questionIds = new ArrayList<>();
    private final List<UUID> gameIds = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final Instant presented = NOW.plusNanos(123456789);

    @BeforeEach void committedFixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var first = new Player("First player", AvatarCode.AVATAR_01, NOW);
            var second = new Player("Second player", AvatarCode.AVATAR_02, NOW);
            entities.persist(first); entities.persist(second);
            playerId = first.getId(); // The second player is an unrelated preservation fixture.
        });
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(500L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F26_3_RECONCILE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F26_3_RECONCILE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 3; number++) {
            String source = "F26_3_RECONCILE_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)", source, timestamp(NOW), timestamp(NOW));
            long id = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(id);
            selected.add(new QuestionSelectionCandidate(id, version(id, 1, number, "Saved question " + number),
                    1, number, subcategory, "question_" + number));
        }
    }

    private OffsetDateTime timestamp(Instant instant) { return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC); }

    private UUID version(long question, int version, int difficulty, String text) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,?,?,?,'VN',?,'First','Second','Third','Fourth','B','Fixture explanation',?,?,?)
                """, id, question, version, difficulty, category, subcategory, text, "question_" + difficulty, "a".repeat(64), timestamp(NOW));
        return id;
    }

    @AfterEach void removeOnlyOwnedCommittedFixtures() {
        for (UUID id : gameIds) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_answers WHERE session_id=?", id);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,
                        inactivity_expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,result=NULL,finished_at=NULL WHERE id=?
                    """, id);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", id);
        }
        for (long id : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", id);
            jdbc.update("DELETE FROM questions WHERE id=?", id);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private UUID create(UUID owner, boolean timed) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = new GameSession(entities.getReference(Player.class, owner), entities.getReference(GameRuleSet.class, ruleId),
                    timed, UUID.randomUUID(), selected, NOW.minusSeconds(1000));
            gameIds.add(game.getId()); games.insert(game); games.flush(); return game.getId();
        });
    }

    private void activate(UUID id, boolean timed, int number, Instant at) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            game.present(number, at, at.plusSeconds(10));
            game.startAnswering(at.plusSeconds(2), timed ? at.plusSeconds(32) : null);
        });
    }

    private UUID correct(UUID id, int number, long score, Instant at) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getCurrentQuestionNumber()).isEqualTo(number);
            var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, score, 100L, false, at);
            answers.insert(answer); game.applyAnswer(answer); games.flush();
            commands.insert(new GamePresentationCommand(game, new UUID(0, number + 10), answer)); games.flush();
            return answer.getId();
        });
    }

    private GameReconciliationService service(Clock clock) {
        return new GameReconciliationService(players, games, answers, timing, scoring, clock);
    }

    private void reconcile(UUID id, Instant now) {
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                service(Clock.fixed(now, ZoneOffset.UTC)).reconcile(playerId, id));
    }

    private void present(UUID id) {
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow()
                        .present(1, presented, presented.plusSeconds(10)));
    }

    private GameSession reload(UUID id) {
        return new TransactionTemplate(transactions).execute(tx -> games.findByIdAndPlayerId(id, playerId).orElseThrow());
    }

    private void preservedExceptSession(Map<String, List<Map<String, Object>>> before) {
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!table.equals("GAME_SESSIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
    }

    @Test void lateTimedPresentationCommitsOneTimeoutAtOriginalDeadlineAndRepeatedCallsPreserveEverything() {
        UUID id = create(playerId, true); present(id);
        // The saved version remains authoritative even if the current catalog changes.
        UUID replacement = version(questionIds.getFirst(), 2, 1, "Replacement");
        jdbc.update("UPDATE question_versions SET correct_answer='D' WHERE id=?", replacement);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED' WHERE id=?", questionIds.getFirst());
        var before = snapshot();
        Instant processed = presented.plusSeconds(100).truncatedTo(ChronoUnit.MICROS);
        reconcile(id, processed);
        var game = reload(id);
        Instant deadline = presented.plusSeconds(40).truncatedTo(ChronoUnit.MICROS);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(game.getResult()).isEqualTo(GameSessionResult.LOST);
        assertThat(game.getFinishedAt()).isEqualTo(deadline); assertThat(game.getLastAnsweredAt()).isEqualTo(deadline);
        assertThat(game.getAnswerStartedAt()).isEqualTo(presented.plusSeconds(10).truncatedTo(ChronoUnit.MICROS));
        assertThat(game.getActivePlayerId()).isNull(); assertThat(game.getScore()).isZero();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var answer = answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 1, playerId).orElseThrow();
            assertThat(answer.getOutcome()).isEqualTo(GameAnswerOutcome.TIMEOUT);
            assertThat(answer.getCorrectOption()).isEqualTo("B"); assertThat(answer.getSelectedOption()).isNull();
            assertThat(answer.getAnsweredAt()).isEqualTo(deadline); assertThat(answer.getRecordedAt()).isEqualTo(processed);
            assertThat(Duration.between(answer.getAnswerStartedAt(), answer.getAnsweredAt())).isEqualTo(Duration.ofSeconds(30));
            assertThat(answer.getId().version()).isEqualTo(7);
            assertThat(answer.getId().getMostSignificantBits() >>> 16).isEqualTo(processed.toEpochMilli());
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_SESSIONS", "GAME_ANSWERS").contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        reconcile(id, processed.plusSeconds(100)); assertThat(snapshot()).isEqualTo(after);
        assertThat(create(playerId, false)).isNotEqualTo(id);
    }

    @Test void timeoutAfterEarnedMilestoneUsesSavedScoringAndKeepsFirstAnswerReceipt() {
        UUID id = create(playerId, true); activate(id, true, 1, presented);
        UUID first = correct(id, 1, 100, presented.plusSeconds(5));
        activate(id, true, 2, presented.plusSeconds(6));
        var before = snapshot();
        reconcile(id, presented.plusSeconds(38));
        assertThat(reload(id).getScore()).isEqualTo(100);
        assertThat(reload(id).getResult()).isEqualTo(GameSessionResult.LOST);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var answer = answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 2, playerId).orElseThrow();
            assertThat(answer.getScore()).isEqualTo(100); assertThat(answer.getGuaranteedScore()).isEqualTo(100);
            assertThat(answer.getAnsweredAt()).isEqualTo(presented.plusSeconds(38).truncatedTo(ChronoUnit.MICROS));
            assertThat(answers.findByIdAndPlayerId(first, playerId).orElseThrow().getOutcome()).isEqualTo(GameAnswerOutcome.CORRECT);
        });
        assertThat(snapshot().get("GAME_PRESENTATION_COMMANDS")).isEqualTo(before.get("GAME_PRESENTATION_COMMANDS"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void inactivityPaysReachedGuaranteeWithoutRewritingPreviousAnswerOrAnyReceipt(boolean timed) {
        UUID id = create(playerId, timed); activate(id, timed, 1, presented);
        correct(id, 1, 100, presented.plusSeconds(5));
        activate(id, timed, 2, presented.plusSeconds(6)); correct(id, 2, 300, presented.plusSeconds(10));
        Instant end = presented.plusSeconds(130).truncatedTo(ChronoUnit.MICROS);
        var before = snapshot(); reconcile(id, end.minusNanos(1000)); assertThat(snapshot()).isEqualTo(before);
        reconcile(id, end);
        var game = reload(id);
        assertThat(game.getResult()).isEqualTo(GameSessionResult.INACTIVITY);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(game.getScore()).isEqualTo(100); assertThat(game.getGuaranteedScore()).isEqualTo(100);
        assertThat(game.getLastAnsweredAt()).isEqualTo(presented.plusSeconds(10).truncatedTo(ChronoUnit.MICROS));
        assertThat(game.getFinishedAt()).isEqualTo(end); assertThat(game.getInactivityExpiresAt()).isEqualTo(end);
        assertThat(game.isTimerEnabled()).isEqualTo(timed); assertThat(game.getActivePlayerId()).isNull();
        preservedExceptSession(before);
        var after = snapshot(); reconcile(id, end.plusSeconds(1000)); assertThat(snapshot()).isEqualTo(after);
    }

    @Test void untimedLateActivationAndLongActiveWaitNeverCreateDeadlineOrRelease() {
        UUID id = create(playerId, false); present(id); var before = snapshot();
        reconcile(id, presented.plusSeconds(300000));
        var game = reload(id);
        assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(game.getAnswerStartedAt()).isEqualTo(presented.plusSeconds(10).truncatedTo(ChronoUnit.MICROS));
        assertThat(game.getExpiresAt()).isNull(); assertThat(game.getInactivityExpiresAt()).isNull();
        assertThat(game.getActivePlayerId()).isEqualTo(playerId); preservedExceptSession(before);
        before = snapshot(); reconcile(id, presented.plusSeconds(400000)); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void rejectedTimeoutInsertRollsBackActivationAndAllowsSameRunToRetry() {
        UUID id = create(playerId, true); present(id); var before = snapshot();
        jdbc.execute("ALTER TABLE game_answers ADD CONSTRAINT test_reject_reconciliation CHECK(outcome<>'TIMEOUT')");
        try {
            assertThatThrownBy(() -> reconcile(id, presented.plusSeconds(100))).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_answers DROP CONSTRAINT test_reject_reconciliation"); }
        reconcile(id, presented.plusSeconds(100)); assertThat(reload(id).getResult()).isEqualTo(GameSessionResult.LOST);
    }

    @Test void publicBeanJoinsCallerTransactionAndRollbackRestoresFlushedInactivityAndOwnership() {
        UUID id = create(playerId, false); Instant early = NOW.minusSeconds(200);
        activate(id, false, 1, early); correct(id, 1, 100, early.plusSeconds(5));
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            reconciliation.reconcile(playerId, id);
            assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, id)).isEqualTo("INACTIVITY");
            assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, id)).isNull();
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
        reconciliation.reconcile(playerId, id);
        assertThat(reload(id).getResult()).isEqualTo(GameSessionResult.INACTIVITY);
        assertThat(reload(id).getScore()).isEqualTo(100);
    }

    @Test void callerRollbackRestoresAlreadyFlushedTimeoutAnswerAndTerminalRelease() {
        UUID id = create(playerId, true); present(id); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            service(Clock.fixed(presented.plusSeconds(100), ZoneOffset.UTC)).reconcile(playerId, id);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, id)).isEqualTo("LOST");
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void foreignPlayerSessionPairCannotChangeOrReadOtherOwnersGame() {
        UUID id = create(playerId, true); present(id); var before = snapshot();
        UUID other = jdbc.queryForList("SELECT id FROM players WHERE id<>?", UUID.class, playerId).getFirst();
        assertThat(catchThrowableOfType(AppException.class, () -> reconciliation.reconcile(other, id)).getErrorCode())
                .isEqualTo(ErrorCode.GAME_SESSION_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void overlappingReconciliationCallsProduceExactlyOneTimeoutAndNoReceipt() throws Exception {
        UUID id = create(playerId, true); present(id);
        var results = contend(playerId, List.of(
                () -> { reconcile(id, presented.plusSeconds(100)); return reload(id).getResult(); },
                () -> { reconcile(id, presented.plusSeconds(100)); return reload(id).getResult(); }));
        assertThat(results).containsExactly(GameSessionResult.LOST, GameSessionResult.LOST);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, id)).isZero();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void freshClockAndStateAreReadAfterObservedRootLockWait(boolean finalizedWhileWaiting) throws Exception {
        UUID id = create(playerId, true); activate(id, true, 1, presented);
        var held = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        var current = new AtomicReference<>(presented.plusSeconds(5));
        Clock clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> current.get());
        try {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
                held.countDown(); waitFor(release);
                if (finalizedWhileWaiting) {
                    var answer = new GameAnswer(game, "A", "B", GameAnswerOutcome.WRONG, 0, 0, false, presented.plusSeconds(5));
                    answers.insert(answer); game.applyAnswer(answer); games.flush();
                }
            }));
            waitFor(held);
            var contender = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                // Preloaded state must be refreshed after the root-lock wait.
                games.findByIdAndPlayerId(id, playerId).orElseThrow();
                service(clock).reconcile(playerId, id);
            }));
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isGreaterThanOrEqualTo(1));
            current.set(presented.plusSeconds(32)); release.countDown(); holder.get(5, TimeUnit.SECONDS); contender.get(5, TimeUnit.SECONDS);
            assertThat(reload(id).getResult()).isEqualTo(GameSessionResult.LOST);
            assertThat(reload(id).getFinishedAt()).isEqualTo(presented.plusSeconds(finalizedWhileWaiting ? 5 : 32).truncatedTo(ChronoUnit.MICROS));
            new TransactionTemplate(transactions).executeWithoutResult(tx ->
                    assertThat(answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 1, playerId).orElseThrow().getOutcome())
                            .isEqualTo(finalizedWhileWaiting ? GameAnswerOutcome.WRONG : GameAnswerOutcome.TIMEOUT));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(1);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
}
