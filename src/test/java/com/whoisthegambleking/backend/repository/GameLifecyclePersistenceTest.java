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
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Lifecycle column/ORM boundaries only; reconciliation and scheduler are not implemented here. */
class GameLifecyclePersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F26_2_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F26_2_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 3; number++) {
            String source = "F26_2_PERSIST_" + number;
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
                    timed, new UUID(0, 1), selected, NOW);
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

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void manualAnswerPersistsSavedIdleDeadlineAndNextPresentationClearsItWithoutChangingHistory(boolean timed) {
        UUID id = create(playerId, timed); activate(id, timed, 1, presented);
        Instant at = presented.plusSeconds(5);
        UUID answerId = correct(id, 1, 100L, at);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getInactivityExpiresAt()).isEqualTo(at.plusSeconds(120).truncatedTo(ChronoUnit.MICROS));
            assertThat(game.getLastAnsweredAt()).isEqualTo(at.truncatedTo(ChronoUnit.MICROS));
            var answer = answers.findByIdAndPlayerId(answerId, playerId).orElseThrow();
            assertThat(answer.getRecordedAt()).isEqualTo(answer.getAnsweredAt());
            assertThat(answer.getRecordedAt()).isEqualTo(at.truncatedTo(ChronoUnit.MICROS));
            assertThat(answer.getId().getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
        });
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow()
                        .present(2, presented.plusSeconds(6), presented.plusSeconds(16)));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getPhase()).isEqualTo(GameSessionPhase.PRESENTING);
            assertThat(game.getInactivityExpiresAt()).isNull();
            assertThat(game.getScore()).isEqualTo(100L); assertThat(game.getGuaranteedScore()).isEqualTo(100L);
            assertThat(game.getLastAnsweredAt()).isEqualTo(at.truncatedTo(ChronoUnit.MICROS));
            assertThat(game.isTimerEnabled()).isEqualTo(timed);
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!table.equals("GAME_SESSIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void inactiveStorageFixturePaysOnlyReachedGuaranteeAndPreservesLastCorrectAnswerAndReceipt(boolean timed) {
        UUID id = create(playerId, timed); activate(id, timed, 1, presented);
        correct(id, 1, 100L, presented.plusSeconds(5));
        activate(id, timed, 2, presented.plusSeconds(6));
        Instant at = presented.plusSeconds(10).truncatedTo(ChronoUnit.MICROS);
        UUID answerId = correct(id, 2, 300L, at);
        var before = snapshot();
        // Fixture only: production inactivity decisions/payout transitions belong to F26.3.
        jdbc.update("""
                UPDATE game_sessions SET phase='FINISHED',result='INACTIVITY',active_player_id=NULL,
                    score=guaranteed_score,finished_at=inactivity_expires_at,revision=revision+1 WHERE id=?
                """, id);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getResult()).isEqualTo(GameSessionResult.INACTIVITY);
            assertThat(game.getScore()).isEqualTo(100L); assertThat(game.getGuaranteedScore()).isEqualTo(100L);
            assertThat(game.getActivePlayerId()).isNull();
            assertThat(game.getLastAnsweredAt()).isEqualTo(at);
            assertThat(game.getFinishedAt()).isEqualTo(at.plusSeconds(120));
            assertThat(game.getInactivityExpiresAt()).isEqualTo(game.getFinishedAt());
            var answer = answers.findByIdAndPlayerId(answerId, playerId).orElseThrow();
            assertThat(answer.getOutcome()).isEqualTo(GameAnswerOutcome.CORRECT);
            assertThat(answer.getScore()).isEqualTo(300L);
            assertThat(answer.getAnsweredAt()).isEqualTo(at);
            assertThat(answer.getRecordedAt()).isEqualTo(at);
            assertThat(answer.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
            var receipt = commands.findBySessionIdAndRequestId(id, new UUID(0, 12)).orElseThrow();
            assertThat(receipt.getAnswerId()).isEqualTo(answerId);
            assertThat(receipt.getRecordedAt()).isEqualTo(at);
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!table.equals("GAME_SESSIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
    }

    @Test void timeoutSnapshotRecordsDeadlineAsEventAndFreshProcessingClockInUuidAndRecordingColumn() {
        UUID id = create(playerId, true); activate(id, true, 1, presented);
        Instant recorded = NOW.plusSeconds(100).plusNanos(987654321);
        Instant deadline = presented.plusSeconds(32).truncatedTo(ChronoUnit.MICROS);
        UUID answerId = new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            var answer = new GameAnswer(game, null, "B", GameAnswerOutcome.TIMEOUT, 0L, 0L, false, deadline, recorded);
            answers.insert(answer); game.applyAnswer(answer); games.flush(); return answer.getId();
        });
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var answer = answers.findByIdAndPlayerId(answerId, playerId).orElseThrow();
            assertThat(answer.getAnsweredAt()).isEqualTo(deadline);
            assertThat(answer.getRecordedAt()).isEqualTo(recorded.truncatedTo(ChronoUnit.MICROS));
            assertThat(answer.getId().version()).isEqualTo(7);
            assertThat(answer.getId().getMostSignificantBits() >>> 16).isEqualTo(recorded.toEpochMilli());
            assertThat(Duration.between(answer.getAnswerStartedAt(), answer.getAnsweredAt())).isEqualTo(Duration.ofSeconds(30));
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(game.getResult()).isEqualTo(GameSessionResult.LOST);
            assertThat(game.getFinishedAt()).isEqualTo(deadline);
            assertThat(game.getLastAnsweredAt()).isEqualTo(deadline);
            assertThat(game.getInactivityExpiresAt()).isNull();
            assertThat(game.getActivePlayerId()).isNull();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, id)).isZero();
    }

    @Test void recordingClockBeforeEventRejectsAndRollsBackAlreadyFlushedAnswerAndIdleDeadline() {
        UUID id = create(playerId, true); activate(id, true, 1, presented);
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            var first = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 100L, 100L, false, presented.plusSeconds(5));
            answers.insert(first); game.applyAnswer(first); games.flush();
            game.present(2, presented.plusSeconds(6), presented.plusSeconds(16));
            game.startAnswering(presented.plusSeconds(7), presented.plusSeconds(37));
            answers.insert(new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT, 300L, 100L, false,
                    presented.plusSeconds(9), presented.plusSeconds(8)));
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("Recording time precedes answer time");
        assertThat(snapshot()).isEqualTo(before);
    }
}
