package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real V23 mapping, FK/CHECK/uniqueness and transaction boundaries; gameplay service is F32.3. */
class FiftyFiftyPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameFiftyFiftyUseRepository uses;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    private UUID owner;
    private UUID otherOwner;
    private UUID rule;
    private UUID gameId;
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F32_2_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F32_2_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F32_2_PERSIST_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(NOW), time(NOW));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth','B','Fixture explanation',?,?,?)
                    """, version, question, number, category, subcategory, "fifty_" + number, "a".repeat(64), time(NOW));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "fifty_" + number));
        }
    }

    @AfterEach void removeOwnedFixtures() {
        if (gameId != null) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
            jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id=?", gameId);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL WHERE id=?
                    """, gameId);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", gameId);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", gameId);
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
            gameId = game.getId(); games.insert(game);
            game.present(1, NOW, NOW.plusSeconds(10));
            game.startAnswering(NOW.plusSeconds(2), timed ? NOW.plusSeconds(32) : null);
            games.flush();
        });
    }

    private UUID save(UUID request, Instant at) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(gameId, owner).orElseThrow();
            var use = new GameFiftyFiftyUse(game, selected.getFirst().versionId(), List.of("A", "D"), at);
            uses.insert(use); games.flush();
            commands.insert(GamePresentationCommand.fiftyFifty(game, request, use)); games.flush();
            return use.getId();
        });
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void committedOutcomeAndReceiptReloadPreserveSavedMappingTimingAndSession(boolean timed) {
        active(timed);
        var before = snapshot();
        UUID request = new UUID(0, 2);
        Instant at = timed ? usedAt : usedAt.plusSeconds(172800);
        UUID id = save(request, at);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var use = uses.findBySessionIdAndPlayerId(gameId, owner).orElseThrow();
            assertThat(use.getId()).isEqualTo(id);
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(at.toEpochMilli());
            assertThat(use.getSessionId()).isEqualTo(gameId);
            assertThat(use.getQuestionNumber()).isEqualTo(1);
            assertThat(use.getQuestionVersionId()).isEqualTo(selected.getFirst().versionId());
            assertThat(use.isTimerEnabled()).isEqualTo(timed);
            assertThat(use.getUsedAt()).isEqualTo(at);
            assertThat(List.of(use.getEliminatedOptionOne(), use.getEliminatedOptionTwo())).containsExactly("A", "D");
            assertThat(uses.findBySessionIdAndPlayerId(gameId, otherOwner)).isEmpty();
            assertThat(uses.findBySessionIdAndPlayerId(new UUID(0, 999), owner)).isEmpty();
            var receipt = commands.findBySessionIdAndRequestId(gameId, request).orElseThrow();
            assertThat(receipt.getFiftyFiftyId()).isEqualTo(id);
            assertThat(receipt.getAction()).isEqualTo(GamePresentationAction.FIFTY_FIFTY);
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
            if (!List.of("GAME_FIFTY_FIFTY_USES", "GAME_PRESENTATION_COMMANDS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"eliminated_option_one=NULL", "eliminated_option_one='Z'",
            "eliminated_option_two=eliminated_option_one", "eliminated_option_one='D',eliminated_option_two='A'",
            "question_number=2", "timer_enabled=FALSE", "used_at=NULL"})
    void invalidOutcomeCannotOverwriteSavedRows(String change) {
        active(true); save(new UUID(0, 2), usedAt);
        // Isolate the outcome's own CHECK/FKs, rather than failing through its dependent receipt.
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_fifty_fifty_uses SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anotherQuestionInSameSessionCannotConsumeFiftyFiftyAgain() {
        active(true); save(new UUID(0, 2), usedAt);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO game_fifty_fifty_uses(id,session_id,question_number,question_version_id,timer_enabled,
                    eliminated_option_one,eliminated_option_two,used_at)
                VALUES (?,?,2,?,TRUE,'A','C',?)
                """, UuidCreator.getTimeOrderedEpoch(usedAt), gameId, selected.get(1).versionId(), time(usedAt)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fifty_fifty_id=NULL", "timer_enabled=NULL", "recorded_at=recorded_at + INTERVAL '1' SECOND",
            "action='START_ANSWERING'", "phase='PRESENTING'", "selected_option='A'",
            "expires_at=NULL", "score=0"})
    void malformedOrUnboundReceiptCannotOverwriteSavedRows(String change) {
        active(true); save(new UUID(0, 2), usedAt);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void duplicateRequestRollsBackOutcomeWhilePreservingExistingCommandAndGame() {
        active(true); UUID request = new UUID(0, 2);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> commands.insert(new GamePresentationCommand(
                games.findByIdAndPlayerId(gameId, owner).orElseThrow(), request,
                GamePresentationAction.START_ANSWERING, usedAt)));
        var before = snapshot();
        assertThatThrownBy(() -> save(request, usedAt)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void exactTimedExpiryRejectsReceiptAndRollsBackFlushedOutcome() {
        active(true); var before = snapshot();
        assertThatThrownBy(() -> save(new UUID(0, 2), NOW.plusSeconds(32)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void receiptPreventsOutcomeAndSavedQuestionDeletionAndSecondReceiptForSameUse() {
        active(false); UUID request = new UUID(0, 2); save(request, usedAt);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=1", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, owner).orElseThrow();
            var use = uses.findBySessionIdAndPlayerId(gameId, owner).orElseThrow();
            commands.insert(GamePresentationCommand.fiftyFifty(game, new UUID(0, 3), use)); games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }
}
