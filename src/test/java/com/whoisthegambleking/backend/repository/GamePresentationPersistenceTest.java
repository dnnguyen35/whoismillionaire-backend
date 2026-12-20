package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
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
import org.springframework.dao.OptimisticLockingFailureException;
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

/** Committed aggregate/owned projection checks reuse the existing H2 context. */
class GamePresentationPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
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
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, 86400, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F23_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F23_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F23_PERSIST_" + number;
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
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL WHERE id=?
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

    @Test void eitherTimingChoiceStartsCreatedWithNoQuestionOrRunningClock() {
        UUID timed = create(playerId, true); UUID untimed = create(otherPlayerId, false);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (var game : List.of(games.findByIdAndPlayerId(timed, playerId).orElseThrow(),
                    games.findByIdAndPlayerId(untimed, otherPlayerId).orElseThrow())) {
                assertThat(game.getPhase()).isEqualTo(GameSessionPhase.CREATED);
                assertThat(game.getCurrentQuestionNumber()).isNull();
                assertThat(game.getPresentedAt()).isNull(); assertThat(game.getPresentationExpiresAt()).isNull();
                assertThat(game.getAnswerStartedAt()).isNull(); assertThat(game.getExpiresAt()).isNull();
            }
            assertThat(games.findCurrentQuestionByIdAndPlayerId(timed, playerId)).isEmpty();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void presentationAndAnswerTimingRoundTripAtStableDatabasePrecisionWithoutChangingCreationOrSelection(boolean timed) {
        UUID id = create(playerId, timed); var before = snapshot(); present(id, playerId, 1);
        Instant start = timed ? presented.plusSeconds(2) : presentationEnd;
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var loaded = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(loaded.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
            assertThat(loaded.getCurrentQuestionNumber()).isEqualTo(1);
            assertThat(loaded.getPresentedAt()).isEqualTo(presented.truncatedTo(ChronoUnit.MICROS));
            assertThat(loaded.getPresentationExpiresAt()).isEqualTo(presentationEnd.truncatedTo(ChronoUnit.MICROS));
            assertThat(loaded.getAnswerStartedAt()).isNull(); assertThat(loaded.getExpiresAt()).isNull();
            assertThat(loaded.getRevision()).isEqualTo(1);
            loaded.startAnswering(start, timed ? start.plusSeconds(30) : null);
            assertThat(loaded.getAnswerStartedAt()).isEqualTo(start.truncatedTo(ChronoUnit.MICROS));
        });
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var loaded = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(loaded.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
            assertThat(loaded.getAnswerStartedAt()).isEqualTo(start.truncatedTo(ChronoUnit.MICROS));
            assertThat(loaded.getExpiresAt()).isEqualTo(timed ? start.plusSeconds(30).truncatedTo(ChronoUnit.MICROS) : null);
            assertThat(loaded.getPresentedAt()).isEqualTo(presented.truncatedTo(ChronoUnit.MICROS));
            assertThat(loaded.getPresentationExpiresAt()).isEqualTo(presentationEnd.truncatedTo(ChronoUnit.MICROS));
            assertThat(loaded.getRevision()).isEqualTo(2);
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!table.equals("GAME_SESSIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        for (String column : List.of("ID", "PLAYER_ID", "RULE_SET_ID", "MODE", "TIMER_ENABLED", "CREATE_REQUEST_ID", "ACTIVE_PLAYER_ID", "CREATED_AT")) {
            assertThat(after.get("GAME_SESSIONS").getFirst().get(column)).as(column).isEqualTo(before.get("GAME_SESSIONS").getFirst().get(column));
        }
    }

    @Test void currentProjectionIsOwnedAndUsesOnlyTheFrozenVersionEvenAfterCatalogReplacementOrDisable() {
        UUID first = create(playerId, true); UUID other = create(otherPlayerId, false);
        present(first, playerId, 1); present(other, otherPlayerId, 2);
        version(questionIds.getFirst(), 2, 3, "New bank question");
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED',revision=revision+1 WHERE id=?", questionIds.getFirst());
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(games.findCurrentQuestionByIdAndPlayerId(first, playerId)).contains(new GameCurrentQuestion(
                    1, selected.getFirst().versionId(), 1, 1, "Saved question 1", "First", "Second", "Third", "Fourth"));
            assertThat(games.findCurrentQuestionByIdAndPlayerId(other, otherPlayerId).orElseThrow().questionNumber()).isEqualTo(2);
            assertThat(games.findCurrentQuestionByIdAndPlayerId(first, otherPlayerId)).isEmpty();
            assertThat(games.findCurrentQuestionByIdAndPlayerId(new UUID(0, 99), playerId)).isEmpty();
            assertThat(entities.unwrap(Session.class).getStatistics().getEntityCount()).isZero();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void rolledBackTimingChangesLeaveCreatedStateAndTheEntireSavedRunUntouched() {
        UUID id = create(playerId, true); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            game.present(1, presented, presentationEnd); game.startAnswering(presented, presented.plusSeconds(30));
            games.flush(); tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void databaseStillRejectsAnAbsentSelectedQuestionThroughTheJpaBoundaryAndRollsBack() {
        UUID id = create(playerId, true);
        jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=2", id);
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            games.findByIdAndPlayerId(id, playerId).orElseThrow().present(2, presented, presentationEnd); games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void staleRuntimeWriterCannotOverwriteACommittedPresentation() throws Exception {
        UUID id = create(playerId, true); var executor = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var stale = games.findByIdAndPlayerId(id, playerId).orElseThrow();
                try { executor.submit(() -> present(id, playerId, 1)).get(5, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new IllegalStateException(failure); }
                stale.present(1, presented.plusSeconds(1), presentationEnd.plusSeconds(1)); games.flush();
            })).isInstanceOf(OptimisticLockingFailureException.class);
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var saved = games.findByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(saved.getRevision()).isEqualTo(1);
                assertThat(saved.getPresentedAt()).isEqualTo(presented.truncatedTo(ChronoUnit.MICROS));
                assertThat(saved.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
            });
        } finally { executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue(); }
    }

    @Test void writeLockRefreshesPreloadedPhaseAndTimesAfterARealWaitThenCommitsUntimedActivation() throws Exception {
        UUID id = create(playerId, false);
        var preloaded = new CountDownLatch(1); var updated = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var reader = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                var stale = games.findByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(stale.getPhase()).isEqualTo(GameSessionPhase.CREATED); preloaded.countDown(); waitFor(updated);
                var fresh = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(fresh).isSameAs(stale);
                assertThat(fresh.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
                assertThat(fresh.getPresentedAt()).isEqualTo(presented.truncatedTo(ChronoUnit.MICROS));
                fresh.startAnswering(fresh.getPresentationExpiresAt(), null); games.flush(); return fresh.getRevision();
            }));
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                waitFor(preloaded);
                jdbc.update("""
                        UPDATE game_sessions SET phase='PRESENTING',current_question_number=1,presented_at=?,
                            presentation_expires_at=?,revision=revision+1 WHERE id=?
                        """, timestamp(presented.truncatedTo(ChronoUnit.MICROS)), timestamp(presentationEnd.truncatedTo(ChronoUnit.MICROS)), id);
                updated.countDown(); waitFor(release);
            }));
            waitFor(updated);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(reader.get(5, TimeUnit.SECONDS)).isEqualTo(2L);
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var saved = games.findByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(saved.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
                assertThat(saved.getExpiresAt()).isNull();
                assertThat(saved.getAnswerStartedAt()).isEqualTo(presentationEnd.truncatedTo(ChronoUnit.MICROS));
            });
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
}
