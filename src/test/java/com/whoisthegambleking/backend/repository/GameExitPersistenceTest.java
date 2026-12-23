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
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.hibernate.Session;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real V18 ORM/repository boundaries; exit authorization and command transactions belong to F27.5. */
class GameExitPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    private UUID playerId;
    private UUID ruleId;
    private UUID otherPlayerId;
    private long category;
    private long subcategory;
    private final List<Long> questionIds = new ArrayList<>();
    private final List<UUID> gameIds = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();

    @BeforeEach void committedFixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var first = new Player("First player", AvatarCode.AVATAR_01, NOW);
            var second = new Player("Second player", AvatarCode.AVATAR_02, NOW);
            entities.persist(first); entities.persist(second);
            playerId = first.getId(); otherPlayerId = second.getId();
        });
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(500L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F27_4_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F27_4_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 3; number++) {
            String source = "F27_4_PERSIST_" + number;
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

    private UUID between(boolean timed) {
        UUID id = create(playerId, timed);
        activate(id, timed, 1, NOW.plusSeconds(1));
        correct(id, 1, 100, NOW.plusSeconds(5));
        activate(id, timed, 2, NOW.plusSeconds(6));
        correct(id, 2, 300, NOW.plusSeconds(10));
        return id;
    }

    private UUID finish(UUID id, boolean stop, Instant at, UUID request) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            var from = game.getPhase();
            if (stop) game.finishStopped(at); else game.finishAbandoned(at);
            games.flush();
            var command = GamePresentationCommand.exit(game, request, from);
            commands.insert(command); games.flush();
            return command.getId();
        });
    }

    @ParameterizedTest @CsvSource({"CREATED,true", "CREATED,false", "PRESENTING,true", "QUESTION_ACTIVE,false"})
    void preAnswerAbandonmentRoundTripsNullableMetadataWithoutAnAnswer(String phase, boolean timed) {
        UUID id = create(playerId, timed);
        if (phase.equals("PRESENTING")) new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow().present(1, NOW, NOW.plusSeconds(10));
        });
        if (phase.equals("QUESTION_ACTIVE")) activate(id, timed, 1, NOW);
        UUID request = new UUID(0, 20);
        Instant at = NOW.plusSeconds(5).plusNanos(987654321);
        UUID commandId = finish(id, false, at, request);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            var saved = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            assertThat(game.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
            assertThat(game.getResult()).isEqualTo(GameSessionResult.ABANDONED);
            assertThat(game.getActivePlayerId()).isNull();
            assertThat(game.getFinishedAt()).isEqualTo(at.truncatedTo(ChronoUnit.MICROS));
            assertThat(saved.getId()).isEqualTo(commandId);
            assertThat(commandId.version()).isEqualTo(7);
            assertThat(commandId.getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
            assertThat(saved.getAction()).isEqualTo(GamePresentationAction.ABANDON);
            assertThat(saved.getPhase()).isEqualTo(GameSessionPhase.FINISHED);
            assertThat(saved.getExitFromPhase()).isEqualTo(GameSessionPhase.valueOf(phase));
            assertThat(saved.getTimerEnabled()).isEqualTo(timed);
            assertThat(saved.getResult()).isEqualTo(game.getResult());
            assertThat(saved.getScore()).isZero(); assertThat(saved.getGuaranteedScore()).isZero();
            assertThat(saved.getFinishedAt()).isEqualTo(game.getFinishedAt());
            assertThat(saved.getRecordedAt()).isEqualTo(game.getFinishedAt());
            assertThat(saved.getLastAnsweredAt()).isNull(); assertThat(saved.getInactivityExpiresAt()).isNull();
            assertThat(saved.getAnswerId()).isNull(); assertThat(saved.getSelectedOption()).isNull();
            assertThat(saved.getQuestionNumber()).isEqualTo(game.getCurrentQuestionNumber());
            assertThat(saved.getPresentedAt()).isEqualTo(game.getPresentedAt());
            assertThat(saved.getPresentationExpiresAt()).isEqualTo(game.getPresentationExpiresAt());
            assertThat(saved.getAnswerStartedAt()).isEqualTo(game.getAnswerStartedAt());
            assertThat(saved.getExpiresAt()).isNull();
            if (phase.equals("CREATED")) {
                assertThat(saved.getQuestionNumber()).isNull();
                assertThat(saved.getPresentedAt()).isNull(); assertThat(saved.getPresentationExpiresAt()).isNull();
            }
            assertThat(games.findActiveByPlayerId(playerId)).isEmpty();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isZero();
        // A committed exit releases the UNIQUE active-player slot for a different timing choice.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var next = new GameSession(entities.getReference(Player.class, playerId), entities.getReference(GameRuleSet.class, ruleId),
                    !timed, new UUID(0, 2), selected, at);
            gameIds.add(next.getId()); games.insert(next); games.flush();
        });
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void betweenQuestionExitPreservesWindowsAnswersAndOldReceiptsWithDistinctPayouts(boolean stop, boolean timed) {
        UUID id = between(timed);
        var before = snapshot();
        UUID request = new UUID(0, 30);
        finish(id, stop, NOW.plusSeconds(100), request); // Previous timed answer window already expired.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            var receipt = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            assertThat(game.getResult()).isEqualTo(stop ? GameSessionResult.STOPPED : GameSessionResult.ABANDONED);
            assertThat(game.getScore()).isEqualTo(stop ? 300 : 100);
            assertThat(game.getGuaranteedScore()).isEqualTo(100);
            assertThat(game.getLastAnsweredAt()).isEqualTo(NOW.plusSeconds(10));
            assertThat(game.getInactivityExpiresAt()).isEqualTo(NOW.plusSeconds(130));
            assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(38) : null);
            assertThat(receipt.getExitFromPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
            assertThat(receipt.getScore()).isEqualTo(game.getScore());
            assertThat(receipt.getGuaranteedScore()).isEqualTo(game.getGuaranteedScore());
            assertThat(receipt.getLastAnsweredAt()).isEqualTo(game.getLastAnsweredAt());
            assertThat(receipt.getInactivityExpiresAt()).isEqualTo(game.getInactivityExpiresAt());
            var original = commands.findBySessionIdAndRequestId(id, new UUID(0, 12)).orElseThrow();
            assertThat(original.getExitFromPhase()).isNull(); assertThat(original.getTimerEnabled()).isNull();
            assertThat(original.getResult()).isNull(); assertThat(original.getScore()).isNull();
            assertThat(original.getGuaranteedScore()).isNull(); assertThat(original.getFinishedAt()).isNull();
        });
        var after = snapshot();
        assertThat(after.get("GAME_ANSWERS")).isEqualTo(before.get("GAME_ANSWERS"));
        assertThat(after.get("GAME_PRESENTATION_COMMANDS")).containsAll(before.get("GAME_PRESENTATION_COMMANDS"));
        var old = before.get("GAME_SESSIONS").stream().filter(r -> id.equals(r.get("ID"))).findFirst().orElseThrow();
        var fresh = after.get("GAME_SESSIONS").stream().filter(r -> id.equals(r.get("ID"))).findFirst().orElseThrow();
        for (String column : List.of("SCORE", "RESULT", "FINISHED_AT", "ACTIVE_PLAYER_ID", "PHASE", "REVISION")) {
            old.remove(column); fresh.remove(column);
        }
        assertThat(fresh).isEqualTo(old);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void laterUntimedQuestionExitPreservesPreviousAnswerAndNeverCreatesADeadline(boolean stop) {
        UUID id = between(false);
        activate(id, false, 3, NOW.plusSeconds(11));
        var before = snapshot(); UUID request = new UUID(0, 40);
        finish(id, stop, NOW.plusSeconds(172800), request);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var receipt = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            assertThat(receipt.getQuestionNumber()).isEqualTo(3);
            assertThat(receipt.getExitFromPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
            assertThat(receipt.getLastAnsweredAt()).isEqualTo(NOW.plusSeconds(10));
            assertThat(receipt.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(13));
            assertThat(receipt.getExpiresAt()).isNull(); assertThat(receipt.getInactivityExpiresAt()).isNull();
            assertThat(receipt.getScore()).isEqualTo(stop ? 300 : 100);
        });
        assertThat(snapshot().get("GAME_ANSWERS")).isEqualTo(before.get("GAME_ANSWERS"));
    }

    @Test void resultQueryIsOwnedFinishedOnlyAndLoadsNoEntitiesOrQuestionBank() {
        UUID id = create(playerId, true);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(games.findResultByIdAndPlayerId(id, playerId)).isEmpty();
        });
        finish(id, false, NOW.plusSeconds(1), new UUID(0, 50));
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var result = games.findResultByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(result.sessionId()).isEqualTo(id); assertThat(result.ruleSetId()).isEqualTo(ruleId);
            assertThat(result.mode()).isEqualTo(GameMode.CHALLENGE);
            assertThat(result.timerEnabled()).isTrue(); assertThat(result.result()).isEqualTo(GameSessionResult.ABANDONED);
            assertThat(result.questionNumber()).isNull(); assertThat(result.score()).isZero();
            assertThat(result.guaranteedScore()).isZero(); assertThat(result.createdAt()).isEqualTo(NOW);
            assertThat(result.lastAnsweredAt()).isNull(); assertThat(result.finishedAt()).isEqualTo(NOW.plusSeconds(1));
            assertThat(games.findResultByIdAndPlayerId(id, otherPlayerId)).isEmpty();
            assertThat(games.findResultByIdAndPlayerId(new UUID(0, 99), playerId)).isEmpty();
            assertThat(entities.unwrap(Session.class).getStatistics().getEntityCount()).isZero();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void rejectedDuplicateReceiptRollsBackAlreadyFlushedExitAndActiveSlotRelease() {
        UUID id = between(true); var before = snapshot();
        assertThatThrownBy(() -> finish(id, true, NOW.plusSeconds(100), new UUID(0, 12)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(games.findActiveByPlayerId(playerId).orElseThrow().getId()).isEqualTo(id);
            assertThat(games.findResultByIdAndPlayerId(id, playerId)).isEmpty();
        });
    }

    @Test void immutableReceiptCannotBeRewrittenThroughManagedJpaEdits() {
        UUID id = create(playerId, false); UUID request = new UUID(0, 60);
        finish(id, false, NOW.plusSeconds(1), request); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var saved = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            ReflectionTestUtils.setField(saved, "score", 999L);
            ReflectionTestUtils.setField(saved, "timerEnabled", true);
            ReflectionTestUtils.setField(saved, "result", GameSessionResult.WON);
            ReflectionTestUtils.setField(saved, "questionNumber", 1);
            games.flush(); entities.clear();
            var fresh = commands.findBySessionIdAndRequestId(id, request).orElseThrow();
            assertThat(fresh.getScore()).isZero(); assertThat(fresh.getTimerEnabled()).isFalse();
            assertThat(fresh.getResult()).isEqualTo(GameSessionResult.ABANDONED); assertThat(fresh.getQuestionNumber()).isNull();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void invalidTerminalOrBackwardMutationCannotReplaceACommittedExit() {
        UUID id = create(playerId, false); var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            game.finishStopped(NOW);
        })).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            GamePresentationCommand.exit(game, new UUID(0, 70), GameSessionPhase.CREATED);
        })).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow().finishAbandoned(NOW.minusSeconds(1));
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
        finish(id, false, NOW, new UUID(0, 70)); var finished = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow().finishAbandoned(NOW.plusSeconds(1));
        })).isInstanceOf(IllegalStateException.class);
        assertThat(snapshot()).isEqualTo(finished);
    }
}
