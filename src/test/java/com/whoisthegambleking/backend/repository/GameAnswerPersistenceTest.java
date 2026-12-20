package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** V15 ORM, owned query and atomicity checks reuse the guarded offline H2 context. */
class GameAnswerPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    private UUID playerId;
    private UUID otherPlayerId;
    private UUID ruleId;
    private long category;
    private long subcategory;
    private final List<Long> questionIds = new ArrayList<>();
    private final List<UUID> gameIds = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final Instant presented = NOW.plusNanos(123456789);
    private final Instant presentationEnd = presented.plusSeconds(10);

    @BeforeEach void committedFixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var first = new Player("First player", AvatarCode.AVATAR_01, NOW);
            var second = new Player("Second player", AvatarCode.AVATAR_02, NOW);
            entities.persist(first); entities.persist(second);
            playerId = first.getId(); otherPlayerId = second.getId();
        });
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(Long.MAX_VALUE, true)),
                10, 86400, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F24_3_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F24_3_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F24_3_PERSIST_" + number;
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
                        score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id=?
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
                    timed, new UUID(0, 1), selected, NOW);
            gameIds.add(game.getId()); games.insert(game); games.flush(); return game.getId();
        });
    }

    private void present(UUID id, UUID owner, int number) {
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                games.lockCurrentByIdAndPlayerId(id, owner).orElseThrow().present(number, presented, presentationEnd));
    }

    private void activate(UUID id, UUID owner, boolean timed, int number) {
        present(id, owner, number);
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                games.lockCurrentByIdAndPlayerId(id, owner).orElseThrow()
                        .startAnswering(presented.plusSeconds(2), timed ? presented.plusSeconds(32) : null));
    }

    // Fixed persistence fixtures, not a submission/scoring service. Business integration belongs to F24.4.
    private GameAnswer answer(GameSession game, String selectedOption, GameAnswerOutcome outcome, boolean won, Instant at) {
        long score = outcome == GameAnswerOutcome.CORRECT ? (won ? Long.MAX_VALUE : 100L) : 0L;
        return new GameAnswer(game, selectedOption, "B", outcome, score, won ? Long.MAX_VALUE : 0L, won, at);
    }

    // Test-only SQL exercises mapped summary reload; no production state-transition API is added in this step.
    private void summary(GameAnswer answer) {
        boolean finished = answer.getPhase() == GameSessionPhase.FINISHED;
        jdbc.update("""
                UPDATE game_sessions SET phase=?,score=?,guaranteed_score=?,last_answered_at=?,inactivity_expires_at=?,
                    result=?,finished_at=?,active_player_id=CASE WHEN ? THEN NULL ELSE player_id END,
                    revision=revision+1 WHERE id=?
                """, answer.getPhase().name(), answer.getScore(), answer.getGuaranteedScore(), timestamp(answer.getAnsweredAt()),
                finished ? null : timestamp(answer.getAnsweredAt().plusSeconds(entities.find(GameSession.class, answer.getSessionId()).getRuleSet().getInactivitySeconds())),
                finished ? (answer.isWon() ? "WON" : "LOST") : null,
                finished ? timestamp(answer.getAnsweredAt()) : null, finished, answer.getSessionId());
    }

    private UUID save(UUID id, UUID owner, String option, GameAnswerOutcome outcome, boolean won, Instant at, UUID request) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, owner).orElseThrow();
            var answer = answer(game, option, outcome, won, at);
            answers.insert(answer);
            if (request != null) commands.insert(new GamePresentationCommand(game, request, answer));
            games.flush();
            summary(answer);
            return answer.getId();
        });
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void committedAnswerReceiptAndSessionReloadRetainTimingPrecisionIdentityAndEarnedScore(boolean timed) {
        UUID id = create(playerId, timed); activate(id, playerId, timed, 1);
        Instant at = timed ? presented.plusSeconds(5) : presented.plusSeconds(172800);
        UUID request = new UUID(0, 2);
        var before = snapshot();
        UUID answerId = save(id, playerId, "B", GameAnswerOutcome.CORRECT, false, at, request);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var answer = answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 1, playerId).orElseThrow();
            assertThat(answer.getId()).isEqualTo(answerId);
            assertThat(answer.getId().version()).isEqualTo(7);
            assertThat(answer.getId().getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
            assertThat(answer.getSelectedOption()).isEqualTo("B");
            assertThat(answer.getCorrectOption()).isEqualTo("B");
            assertThat(answer.getOutcome()).isEqualTo(GameAnswerOutcome.CORRECT);
            assertThat(answer.isTimerEnabled()).isEqualTo(timed);
            assertThat(answer.getAnsweredAt()).isEqualTo(at.truncatedTo(ChronoUnit.MICROS));
            assertThat(answer.getAnswerStartedAt()).isEqualTo(presented.plusSeconds(2).truncatedTo(ChronoUnit.MICROS));
            assertThat(answer.getExpiresAt()).isEqualTo(timed ? presented.plusSeconds(32).truncatedTo(ChronoUnit.MICROS) : null);
            assertThat(answer.getScore()).isEqualTo(100L);
            assertThat(answer.getGuaranteedScore()).isZero();
            assertThat(answer.isWon()).isFalse();
            var receipt = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            assertThat(receipt.getAction()).isEqualTo(GamePresentationAction.SUBMIT_ANSWER);
            assertThat(receipt.getAnswerId()).isEqualTo(answerId);
            assertThat(receipt.getSelectedOption()).isEqualTo("B");
            assertThat(receipt.getRecordedAt()).isEqualTo(answer.getAnsweredAt());
            assertThat(receipt.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
            assertThat(receipt.getExpiresAt()).isEqualTo(answer.getExpiresAt());
            assertThat(receipt.getId().version()).isEqualTo(7);
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
            assertThat(game.getScore()).isEqualTo(answer.getScore());
            assertThat(game.getGuaranteedScore()).isEqualTo(answer.getGuaranteedScore());
            assertThat(game.getLastAnsweredAt()).isEqualTo(answer.getAnsweredAt());
            assertThat(game.getResult()).isNull(); assertThat(game.getFinishedAt()).isNull();
            assertThat(game.getActivePlayerId()).isEqualTo(playerId);
            assertThat(game.getRevision()).isEqualTo(3);
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS", "GAME_SESSIONS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
    }

    @ParameterizedTest @ValueSource(strings = {"WON", "WRONG", "TIMEOUT"})
    void terminalResultScoreAndReleasedOwnershipReloadIncludingUntimedWinAndExactTimeout(String result) {
        boolean won = result.equals("WON");
        boolean timed = !won;
        UUID id = create(playerId, timed); activate(id, playerId, timed, won ? 2 : 1);
        GameAnswerOutcome outcome = won ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.valueOf(result);
        Instant at = presented.plusSeconds(result.equals("TIMEOUT") ? 32 : 5).truncatedTo(ChronoUnit.MICROS);
        UUID answerId = save(id, playerId, result.equals("TIMEOUT") ? null : won ? "B" : "A", outcome, won, at, null);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var answer = answers.findByIdAndPlayerId(answerId, playerId).orElseThrow();
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
            assertThat(game.getResult()).isEqualTo(won ? GameSessionResult.WON : GameSessionResult.LOST);
            assertThat(game.getScore()).isEqualTo(won ? Long.MAX_VALUE : 0L);
            assertThat(game.getGuaranteedScore()).isEqualTo(game.getScore());
            assertThat(game.getFinishedAt()).isEqualTo(at);
            assertThat(game.getLastAnsweredAt()).isEqualTo(at);
            assertThat(game.getActivePlayerId()).isNull();
            assertThat(games.findActiveByPlayerId(playerId)).isEmpty();
            assertThat(answer.getOutcome()).isEqualTo(outcome);
            assertThat(answer.isWon()).isEqualTo(won);
            assertThat(answer.getSelectedOption()).isEqualTo(result.equals("TIMEOUT") ? null : won ? "B" : "A");
            assertThat(answer.getExpiresAt()).isEqualTo(timed ? presented.plusSeconds(32).truncatedTo(ChronoUnit.MICROS) : null);
        });
    }

    @Test void currentEvaluationUsesOwnedFrozenVersionAndRedactsAnswerWhilePresentationStillUsesSameOptionIdentity() {
        UUID id = create(playerId, true);
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                assertThat(games.findCurrentAnswerKeyByIdAndPlayerId(id, playerId)).isEmpty());
        activate(id, playerId, true, 1);
        UUID replacement = version(questionIds.getFirst(), 2, 3, "Replacement question");
        jdbc.update("UPDATE question_versions SET correct_answer='D',explanation='Replacement explanation' WHERE id=?", replacement);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED',revision=revision+1 WHERE id=?", questionIds.getFirst());
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var key = games.findCurrentAnswerKeyByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(key.questionVersionId()).isEqualTo(selected.getFirst().versionId());
            assertThat(key.correctOption()).isEqualTo("B");
            assertThat(key.explanation()).isEqualTo("Fixture explanation");
            assertThat(key.toString()).isEqualTo("GameAnswerKey[questionNumber=1, questionVersionId=" + selected.getFirst().versionId() + "]");
            GameCurrentQuestion display = games.findCurrentQuestionByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(display.questionVersionId()).isEqualTo(key.questionVersionId());
            assertThat(display.optionB()).isEqualTo("Second");
            assertThat(games.findCurrentAnswerKeyByIdAndPlayerId(id, otherPlayerId)).isEmpty();
            assertThat(games.findCurrentAnswerKeyByIdAndPlayerId(new UUID(0, 99), playerId)).isEmpty();
            assertThat(entities.unwrap(Session.class).getStatistics().getEntityCount()).isZero();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void ownedLookupsPreserveLegacyV4AnswerAndDoNotReturnForeignMissingOrDifferentQuestion() {
        UUID id = create(playerId, false); activate(id, playerId, false, 1);
        UUID issued = save(id, playerId, "B", GameAnswerOutcome.CORRECT, false, presented.plusSeconds(5), null);
        UUID legacy = UUID.fromString("bc45c1a3-e103-4a4e-9b21-84a18a416155");
        jdbc.update("UPDATE game_answers SET id=? WHERE id=?", legacy, issued);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(answers.findByIdAndPlayerId(legacy, playerId).orElseThrow().getId().version()).isEqualTo(4);
            assertThat(answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 1, playerId).orElseThrow().getId()).isEqualTo(legacy);
            assertThat(answers.findByIdAndPlayerId(legacy, otherPlayerId)).isEmpty();
            assertThat(answers.findByIdAndPlayerId(issued, playerId)).isEmpty();
            assertThat(answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 1, otherPlayerId)).isEmpty();
            assertThat(answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 2, playerId)).isEmpty();
            assertThat(answers.findBySessionIdAndQuestionNumberAndPlayerId(new UUID(0, 99), 1, playerId)).isEmpty();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void immutableAnswerAndReceiptStayAtOriginalQuestionAfterSessionMovesToNextPresentation() {
        UUID id = create(playerId, true); activate(id, playerId, true, 1);
        UUID legacyRequest = new UUID(0, 3); UUID request = new UUID(0, 4);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            commands.insert(new GamePresentationCommand(game, legacyRequest, GamePresentationAction.START_ANSWERING,
                    presented.plusSeconds(3).truncatedTo(ChronoUnit.MICROS)));
        });
        UUID answerId = save(id, playerId, "B", GameAnswerOutcome.CORRECT, false, presented.plusSeconds(5), request);
        jdbc.update("""
                UPDATE game_sessions SET phase='PRESENTING',current_question_number=2,presented_at=?,
                    presentation_expires_at=?,answer_started_at=NULL,expires_at=NULL,inactivity_expires_at=NULL,revision=revision+1 WHERE id=?
                """, timestamp(presented.plusSeconds(6).truncatedTo(ChronoUnit.MICROS)),
                timestamp(presented.plusSeconds(16).truncatedTo(ChronoUnit.MICROS)), id);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var receipt = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            var answer = answers.findByIdAndPlayerId(receipt.getAnswerId(), playerId).orElseThrow();
            assertThat(answer.getId()).isEqualTo(answerId);
            assertThat(answer.getQuestionNumber()).isEqualTo(1);
            assertThat(receipt.getQuestionNumber()).isEqualTo(1);
            assertThat(receipt.getPresentedAt()).isEqualTo(presented.truncatedTo(ChronoUnit.MICROS));
            assertThat(receipt.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
            var legacy = commands.findBySessionIdAndRequestId(id, legacyRequest).orElseThrow();
            assertThat(legacy.getAnswerId()).isNull(); assertThat(legacy.getSelectedOption()).isNull();
            assertThat(legacy.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
            // Deliberately dirty managed immutable snapshots: Hibernate must not write either mutation.
            ReflectionTestUtils.setField(answer, "score", 999L);
            ReflectionTestUtils.setField(receipt, "selectedOption", "A");
            games.flush(); entities.clear();
            assertThat(answers.findByIdAndPlayerId(answerId, playerId).orElseThrow().getScore()).isEqualTo(100L);
            assertThat(commands.findBySessionIdAndRequestId(id, request).orElseThrow().getSelectedOption()).isEqualTo("B");
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void duplicateFinalAnswerRejectedThroughJpaRollsBackSummaryAndPreservesFirstResult() {
        UUID id = create(playerId, true); activate(id, playerId, true, 1);
        // Keep the first snapshot's session active to isolate the database unique constraint.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            answers.insert(answer(game, "B", GameAnswerOutcome.CORRECT, false, presented.plusSeconds(5)));
        });
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            var duplicate = answer(game, "A", GameAnswerOutcome.WRONG, false, presented.plusSeconds(6));
            summary(duplicate);
            answers.insert(duplicate); games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void mismatchedReceiptPayloadRejectedThroughJpaRollsBackFlushedAnswerAndTerminalRelease() {
        UUID id = create(playerId, true); activate(id, playerId, true, 1);
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            var answer = answer(game, "A", GameAnswerOutcome.WRONG, false, presented.plusSeconds(5));
            answers.insert(answer); games.flush(); summary(answer);
            var invalid = new GamePresentationCommand(game, new UUID(0, 5), answer);
            ReflectionTestUtils.setField(invalid, "selectedOption", "B");
            commands.insert(invalid); games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void callerRollbackAfterSuccessfulFlushRestoresAnswerReceiptSummaryAndActiveOwner() {
        UUID id = create(playerId, false); activate(id, playerId, false, 1);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            var answer = answer(game, "A", GameAnswerOutcome.WRONG, false, presented.plusSeconds(5));
            answers.insert(answer); games.flush();
            commands.insert(new GamePresentationCommand(game, new UUID(0, 6), answer));
            games.flush(); summary(answer);
            assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, id)).isEqualTo("LOST");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, id)).isEqualTo(1);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void ownedLockRefreshesPreloadedAnswerSummaryAfterObservedH2WriteWait() throws Exception {
        UUID id = create(playerId, false); activate(id, playerId, false, 2);
        var preloaded = new CountDownLatch(1); var updated = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var reader = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                var stale = games.findByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(stale.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
                assertThat(stale.getScore()).isZero(); preloaded.countDown(); waitFor(updated);
                var fresh = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(fresh).isSameAs(stale);
                assertThat(fresh.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
                assertThat(fresh.getResult()).isEqualTo(GameSessionResult.WON);
                assertThat(fresh.getScore()).isEqualTo(Long.MAX_VALUE);
                assertThat(fresh.getGuaranteedScore()).isEqualTo(Long.MAX_VALUE);
                assertThat(fresh.getFinishedAt()).isEqualTo(presented.plusSeconds(5).truncatedTo(ChronoUnit.MICROS));
                assertThat(fresh.getLastAnsweredAt()).isEqualTo(fresh.getFinishedAt());
                assertThat(fresh.getActivePlayerId()).isNull();
                assertThat(fresh.getExpiresAt()).isNull();
                assertThat(answers.findBySessionIdAndQuestionNumberAndPlayerId(id, 2, playerId).orElseThrow().getOutcome())
                        .isEqualTo(GameAnswerOutcome.CORRECT);
                return fresh.getRevision();
            }));
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                waitFor(preloaded);
                var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
                var answer = answer(game, "B", GameAnswerOutcome.CORRECT, true, presented.plusSeconds(5));
                answers.insert(answer); games.flush(); summary(answer);
                updated.countDown(); waitFor(release);
            }));
            waitFor(updated);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(reader.get(5, TimeUnit.SECONDS)).isEqualTo(3L);
            var before = snapshot();
            new TransactionTemplate(transactions).executeWithoutResult(tx ->
                    assertThat(games.lockCurrentByIdAndPlayerId(id, otherPlayerId)).isEmpty());
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
}
