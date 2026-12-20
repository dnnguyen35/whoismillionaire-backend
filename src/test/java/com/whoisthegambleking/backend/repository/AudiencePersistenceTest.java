package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real V24 mapping/constraints/rollback; owned gameplay and original/projection DTOs remain F33.4. */
class AudiencePersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository uses;
    @Autowired private GameFiftyFiftyUseRepository fifties;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    private UUID owner;
    private UUID otherOwner;
    private UUID rule;
    private UUID gameId;
    private final List<UUID> gameIds = new ArrayList<>();
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final Instant usedAt = NOW.plusSeconds(5).plusNanos(123456000);

    @BeforeEach void fixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var player = new Player("Fifty player", AvatarCode.AVATAR_01, NOW);
            var other = new Player("Other player", AvatarCode.AVATAR_02, NOW);
            entities.persist(player); entities.persist(other);
            owner = player.getId(); otherOwner = other.getId();
        });
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F33_3_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F33_3_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F33_3_PERSIST_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(NOW), time(NOW));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth','B','Fixture explanation',?,?,?)
                    """, version, question, number, category, subcategory, "audience_" + number, "a".repeat(64), time(NOW));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "audience_" + number));
        }
    }

    @AfterEach void removeOwnedFixtures() {
        for (UUID id : gameIds) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_audience_uses WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id=?", id);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL WHERE id=?
                    """, id);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", id);
        }
        for (var question : selected) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question.questionId());
            jdbc.update("DELETE FROM questions WHERE id=?", question.questionId());
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private OffsetDateTime time(Instant at) { return at == null ? null : at.atOffset(ZoneOffset.UTC); }

    private void active(boolean timed) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = new GameSession(entities.getReference(Player.class, owner),
                    entities.getReference(GameRuleSet.class, rule), timed, new UUID(0, 1), selected, NOW);
            gameId = game.getId(); gameIds.add(gameId); games.insert(game);
            game.present(1, NOW, NOW.plusSeconds(10));
            game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(32) : null);
            games.flush();
        });
    }

    private static Map<String, Integer> originalPoll() { return Map.of("A", 20, "B", 40, "C", 30, "D", 10); }
    private static Map<String, Integer> reducedPoll() { return Map.of("A", 0, "B", 60, "C", 40, "D", 0); }

    private UUID fifty(UUID request) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(gameId, owner).orElseThrow();
            var use = new GameFiftyFiftyUse(game, selected.getFirst().versionId(), List.of("A", "D"), NOW.plusSeconds(3));
            fifties.insert(use); games.flush();
            commands.insert(GamePresentationCommand.fiftyFifty(game, request, use)); games.flush();
            return use.getId();
        });
    }

    private UUID save(UUID request, Instant at, boolean afterFifty) {
        return save(request, at, "B", afterFifty ? reducedPoll() : originalPoll(), afterFifty);
    }

    private UUID save(UUID request, Instant at, String correct, Map<String, Integer> poll, boolean afterFifty) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(gameId, owner).orElseThrow();
            var fifty = afterFifty ? fifties.findBySessionIdAndPlayerId(gameId, owner).orElseThrow() : null;
            var use = new GameAudienceUse(game, selected.getFirst().versionId(), correct, poll, fifty, at);
            uses.insert(use); games.flush();
            commands.insert(GamePresentationCommand.audience(game, request, use)); games.flush();
            return use.getId();
        });
    }

    @ParameterizedTest @CsvSource({"true,false", "false,false", "true,true", "false,true"})
    void originalOutcomeAndReceiptCommitReloadWithExactSavedMappingAndOptionalEliminations(boolean timed, boolean afterFifty) {
        active(timed);
        UUID fiftyId = afterFifty ? fifty(new UUID(0, 2)) : null;
        var before = snapshot(); UUID request = new UUID(0, 3);
        Instant at = timed ? usedAt : usedAt.plusSeconds(172800);
        UUID id = save(request, at, afterFifty);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var use = uses.findBySessionIdAndPlayerId(gameId, owner).orElseThrow();
            assertThat(use.getId()).isEqualTo(id); assertThat(id.version()).isEqualTo(7);
            assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
            assertThat(use.getSessionId()).isEqualTo(gameId);
            assertThat(use.getQuestionNumber()).isEqualTo(1);
            assertThat(use.getQuestionVersionId()).isEqualTo(selected.getFirst().versionId());
            assertThat(use.isTimerEnabled()).isEqualTo(timed);
            assertThat(use.getCorrectOption()).isEqualTo("B");
            assertThat(List.of(use.getPercentageA(), use.getPercentageB(), use.getPercentageC(), use.getPercentageD()))
                    .containsExactly(afterFifty ? 0 : 20, afterFifty ? 60 : 40, afterFifty ? 40 : 30, afterFifty ? 0 : 10);
            assertThat(use.getFiftyFiftyId()).isEqualTo(fiftyId);
            assertThat(use.getEliminatedOptionOne()).isEqualTo(afterFifty ? "A" : null);
            assertThat(use.getEliminatedOptionTwo()).isEqualTo(afterFifty ? "D" : null);
            assertThat(use.getUsedAt()).isEqualTo(at);
            assertThat(uses.findBySessionIdAndPlayerId(gameId, otherOwner)).isEmpty();
            assertThat(uses.findBySessionIdAndPlayerId(new UUID(0, 999), owner)).isEmpty();
            var receipt = commands.findBySessionIdAndRequestId(gameId, request).orElseThrow();
            assertThat(receipt.getAudienceId()).isEqualTo(id);
            assertThat(receipt.getFiftyFiftyId()).isNull();
            assertThat(receipt.getAction()).isEqualTo(GamePresentationAction.ASK_AUDIENCE);
            assertThat(receipt.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
            assertThat(receipt.getTimerEnabled()).isEqualTo(timed);
            assertThat(receipt.getRecordedAt()).isEqualTo(at);
            assertThat(receipt.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(2));
            assertThat(receipt.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(32) : null);
            assertThat(receipt.getId().version()).isEqualTo(7);
            assertThat(receipt.getId().getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_AUDIENCE_USES", "GAME_PRESENTATION_COMMANDS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
    }

    @ParameterizedTest @CsvSource({"A,40,30,20,10", "C,30,20,40,10", "D,30,20,10,40"})
    void allOtherFrozenCorrectLabelsRoundTripThroughRealDatabaseChecks(String correct, int a, int b, int c, int d) {
        // Set fixture content before any session references the immutable version.
        jdbc.update("UPDATE question_versions SET correct_answer=? WHERE id=?", correct, selected.getFirst().versionId());
        active(true);
        save(new UUID(0, 2), usedAt, correct, Map.of("A", a, "B", b, "C", c, "D", d), false);
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                assertThat(uses.findBySessionIdAndPlayerId(gameId, owner).orElseThrow().getCorrectOption()).isEqualTo(correct));
    }

    @ParameterizedTest @ValueSource(strings = {"percentage_a=NULL", "percentage_a=-1", "percentage_b=101",
            "percentage_a=21", "percentage_a=40,percentage_b=40,percentage_c=10,percentage_d=10",
            "percentage_a=50,percentage_b=30,percentage_c=10,percentage_d=10",
            "correct_option='C',percentage_a=20,percentage_b=30,percentage_c=40,percentage_d=10",
            "question_number=2", "timer_enabled=FALSE", "used_at=NULL"})
    void ownPollConstraintsAndFrozenCorrectKeyRejectCorruptionWithoutChangingRows(String change) {
        active(true); save(new UUID(0, 2), usedAt, false);
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_audience_uses SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"fifty_fifty_id=NULL", "eliminated_option_two=NULL", "percentage_a=1,percentage_b=59"})
    void incompleteSnapshotOrNonzeroRemovedShareCannotOverwriteCapturedPoll(String change) {
        active(true); fifty(new UUID(0, 2)); save(new UUID(0, 3), usedAt, true);
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=? AND action='ASK_AUDIENCE'", gameId);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_audience_uses SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void sameLabelsFromForeignFiftyFiftyCannotReplaceExactCapturedUse() {
        active(true); fifty(new UUID(0, 2)); save(new UUID(0, 3), usedAt, true);
        UUID foreign = new TransactionTemplate(transactions).execute(tx -> {
            var game = new GameSession(entities.getReference(Player.class, otherOwner),
                    entities.getReference(GameRuleSet.class, rule), true, new UUID(0, 1), selected, NOW);
            gameIds.add(game.getId()); games.insert(game);
            game.present(1, NOW, NOW.plusSeconds(10)); game.startAnswering(NOW.plusSeconds(2), NOW.plusSeconds(32));
            var use = new GameFiftyFiftyUse(game, selected.getFirst().versionId(), List.of("A", "D"), NOW.plusSeconds(3));
            fifties.insert(use); games.flush(); return use.getId();
        });
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_audience_uses SET fifty_fifty_id=? WHERE session_id=?", foreign, gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void audienceBeforeLaterFiftyFiftyKeepsOriginalPollSnapshotAndReceipt() {
        active(true); save(new UUID(0, 2), usedAt, false);
        var poll = jdbc.queryForList("SELECT * FROM game_audience_uses WHERE session_id=?", gameId);
        var receipt = jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId);
        // Store a later 50:50; no poll projection is written back to original history.
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, owner).orElseThrow();
            var fifty = new GameFiftyFiftyUse(game, selected.getFirst().versionId(), List.of("A", "D"), usedAt.plusSeconds(1));
            fifties.insert(fifty); games.flush();
            commands.insert(GamePresentationCommand.fiftyFifty(game, new UUID(0, 3), fifty)); games.flush();
        });
        assertThat(jdbc.queryForList("SELECT * FROM game_audience_uses WHERE session_id=?", gameId)).isEqualTo(poll);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=? AND action='ASK_AUDIENCE'", gameId))
                .isEqualTo(receipt);
    }

    @Test void secondAudienceOnAnotherSavedQuestionCannotConsumeAgain() {
        active(true); save(new UUID(0, 2), usedAt, false); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO game_audience_uses(id,session_id,question_number,question_version_id,timer_enabled,
                    correct_option,percentage_a,percentage_b,percentage_c,percentage_d,used_at)
                VALUES (?,?,2,?,TRUE,'B',20,40,30,10,?)
                """, UuidCreator.getTimeOrderedEpoch(usedAt), gameId, selected.get(1).versionId(), time(usedAt)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void sharedFiftyFiftyRequestCollisionRollsBackFlushedAudienceWithoutChangingExistingHistory() {
        active(true); UUID request = new UUID(0, 2); fifty(request); var before = snapshot();
        assertThatThrownBy(() -> save(request, usedAt, true)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void exactTimedExpiryRejectsReceiptAndRollsBackFlushedAudience() {
        active(true); var before = snapshot();
        assertThatThrownBy(() -> save(new UUID(0, 2), NOW.plusSeconds(32), false))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"audience_id=NULL", "timer_enabled=NULL", "question_number=NULL",
            "recorded_at=recorded_at + INTERVAL '1' SECOND", "action='FIFTY_FIFTY'", "phase='PRESENTING'",
            "selected_option='A'", "expires_at=NULL", "score=0"})
    void malformedOrUnboundReceiptCannotOverwriteAcceptedSnapshot(String change) {
        active(true); save(new UUID(0, 2), usedAt, false); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void historyDeleteRestrictionsAndUniqueReceiptPreventDanglingOrDuplicateOutcomes() {
        active(false); fifty(new UUID(0, 2)); save(new UUID(0, 3), usedAt, true); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_audience_uses WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=1", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, owner).orElseThrow();
            var use = uses.findBySessionIdAndPlayerId(gameId, owner).orElseThrow();
            commands.insert(GamePresentationCommand.audience(game, new UUID(0, 4), use)); games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void callerRollbackRemovesOutcomeAndReceiptTogetherAfterSuccessfulFlush() {
        active(false); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            save(new UUID(0, 2), usedAt, false);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }
}
