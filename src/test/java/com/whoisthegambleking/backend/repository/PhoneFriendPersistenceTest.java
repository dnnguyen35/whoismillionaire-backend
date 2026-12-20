package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.GamePhoneFriendUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real V25 mapping/constraints and atomic receipt storage; gameplay eligibility remains F34.3. */
class PhoneFriendPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GamePhoneFriendUseRepository uses;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    private UUID advisor;
    private UUID reviewer;
    private final List<UUID> responses = new ArrayList<>();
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
            var player = new Player("Phone player", AvatarCode.AVATAR_01, NOW);
            var other = new Player("Other player", AvatarCode.AVATAR_02, NOW);
            entities.persist(player); entities.persist(other);
            owner = player.getId(); otherOwner = other.getId();
        });
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F34_2_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F34_2_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F34_2_PERSIST_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(NOW), time(NOW));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth','B','Fixture explanation',?,?,?)
                    """, version, question, number, category, subcategory, "phone_" + number, "a".repeat(64), time(NOW));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "phone_" + number));
        }
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var admin = new Account("phone-persistence@example.test", "fixture-hash", AccountRole.ADMIN, NOW);
            var character = new Advisor("Phone advisor", NOW);
            entities.persist(admin); entities.persist(character);
            advisor = character.getId(); reviewer = admin.getId();
            for (var candidate : selected) {
                var response = new AdvisorResponse(character, entities.getReference(QuestionVersion.class, candidate.versionId()),
                        AdvisorResponseRole.PHONE_A_FRIEND, "A", "Approved original wrong suggestion", NOW);
                response.approve(admin, NOW);
                entities.persist(response); responses.add(response.getId());
            }
        });
    }

    @AfterEach void removeOwnedFixtures() {
        for (UUID id : gameIds) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_phone_friend_uses WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id=?", id);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL WHERE id=?
                    """, id);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", id);
        }
        for (UUID response : responses) jdbc.update("DELETE FROM advisor_responses WHERE id=?", response);
        if (advisor != null) jdbc.update("DELETE FROM advisors WHERE id=?", advisor);
        if (reviewer != null) jdbc.update("DELETE FROM accounts WHERE id=?", reviewer);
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

    private UUID save(UUID request, Instant at) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(gameId, owner).orElseThrow();
            var response = entities.find(AdvisorResponse.class, responses.getFirst());
            var use = new GamePhoneFriendUse(game, selected.getFirst().versionId(), response, at);
            uses.insert(use); games.flush();
            commands.insert(GamePresentationCommand.phoneFriend(game, request, use)); games.flush();
            return use.getId();
        });
    }

    @ParameterizedTest @CsvSource({"true,A", "false,B"})
    void exactSuggestionAndReceiptCommitAndReloadInBothTimingModes(boolean timed, String option) {
        // Both correct and intentionally wrong advice are valid; change only unreferenced fixture content.
        jdbc.update("UPDATE advisor_responses SET suggested_option=? WHERE id=?", option, responses.getFirst());
        active(timed); var before = snapshot(); var request = new UUID(0, 2);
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
            assertThat(use.getAdvisorId()).isEqualTo(advisor);
            assertThat(use.getResponseId()).isEqualTo(responses.getFirst());
            assertThat(use.getRole()).isEqualTo(AdvisorResponseRole.PHONE_A_FRIEND);
            assertThat(use.getSuggestedOption()).isEqualTo(option);
            assertThat(use.getUsedAt()).isEqualTo(at);
            assertThat(uses.findBySessionIdAndPlayerId(gameId, otherOwner)).isEmpty();
            assertThat(uses.findBySessionIdAndPlayerId(new UUID(0, 999), owner)).isEmpty();
            var receipt = commands.findBySessionIdAndRequestId(gameId, request).orElseThrow();
            assertThat(receipt.getPhoneFriendId()).isEqualTo(id);
            assertThat(receipt.getAudienceId()).isNull();
            assertThat(receipt.getFiftyFiftyId()).isNull();
            assertThat(receipt.getAction()).isEqualTo(GamePresentationAction.PHONE_A_FRIEND);
            assertThat(receipt.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
            assertThat(receipt.getTimerEnabled()).isEqualTo(timed);
            assertThat(receipt.getRecordedAt()).isEqualTo(at);
            assertThat(receipt.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(2));
            assertThat(receipt.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(32) : null);
            assertThat(receipt.getId().version()).isEqualTo(7);
        });
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_PHONE_FRIEND_USES", "GAME_PRESENTATION_COMMANDS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
    }

    @ParameterizedTest @ValueSource(strings = {"question_number=2", "timer_enabled=FALSE", "advisor_id=NULL",
            "response_id=NULL", "role='ASK_EXPERTS'", "suggested_option='B'", "used_at=NULL"})
    void rejectsCorruptOutcomeBindingsWithoutChangingRows(String change) {
        active(true); save(new UUID(0, 2), usedAt);
        jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_phone_friend_uses SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void anotherVersionsResponseCannotReplaceTheAcceptedSuggestion() {
        active(true); save(new UUID(0, 2), usedAt);
        var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_phone_friend_uses SET response_id=? WHERE session_id=?",
                responses.get(1), gameId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void foreignAdvisorAndExpertContentCannotMasqueradeAsPhoneContent() {
        active(true); save(new UUID(0, 2), usedAt);
        UUID other = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("INSERT INTO advisors(id,display_name,created_at,updated_at) VALUES (?,'Other',?,?)", other, time(NOW), time(NOW));
        try {
            var before = snapshot();
            assertThatThrownBy(() -> jdbc.update("UPDATE game_phone_friend_uses SET advisor_id=? WHERE session_id=?", other, gameId))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
            assertThatThrownBy(() -> jdbc.update("UPDATE advisor_responses SET role='ASK_EXPERTS' WHERE id=?", responses.getFirst()))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.update("DELETE FROM advisors WHERE id=?", other); }
    }

    @Test void secondPhoneUseEvenOnAnotherQuestionIsRejected() {
        active(false); save(new UUID(0, 2), usedAt); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO game_phone_friend_uses(id,session_id,question_number,question_version_id,timer_enabled,
                    advisor_id,response_id,role,suggested_option,used_at)
                VALUES (?,?,2,?,FALSE,?,?,'PHONE_A_FRIEND','A',?)
                """, UuidCreator.getTimeOrderedEpoch(usedAt), gameId, selected.get(1).versionId(), advisor,
                responses.get(1), time(usedAt))).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"phone_friend_id=NULL", "timer_enabled=NULL", "question_number=NULL",
            "recorded_at=recorded_at + INTERVAL '1' SECOND", "action='ASK_AUDIENCE'", "phase='PRESENTING'",
            "selected_option='A'", "expires_at=NULL", "score=0"})
    void rejectsMalformedOrUnboundReceiptWithoutChangingHistory(String change) {
        active(true); save(new UUID(0, 2), usedAt); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET " + change + " WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void existingRequestNamespaceCollisionRollsBackAlreadyFlushedPhoneUse() {
        active(true); UUID request = new UUID(0, 2);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, owner).orElseThrow();
            commands.insert(new GamePresentationCommand(game, request, GamePresentationAction.START_ANSWERING, NOW.plusSeconds(2)));
            games.flush();
        });
        var before = snapshot();
        assertThatThrownBy(() -> save(request, usedAt)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void exactTimedExpiryRollsBackFlushedOutcomeWhenReceiptFails() {
        active(true); var before = snapshot();
        assertThatThrownBy(() -> save(new UUID(0, 2), NOW.plusSeconds(32))).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void untimedReceiptCannotAcquireADeadline() {
        active(false); save(new UUID(0, 2), usedAt); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("UPDATE game_presentation_commands SET expires_at=? WHERE session_id=?",
                time(NOW.plusSeconds(32)), gameId)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void referencedContentAndOutcomeCannotBeDeletedAndDuplicateReceiptCannotBeInserted() {
        active(false); save(new UUID(0, 2), usedAt); var before = snapshot();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_phone_friend_uses WHERE session_id=?", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM advisor_responses WHERE id=?", responses.getFirst()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM game_session_questions WHERE session_id=? AND question_number=1", gameId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, owner).orElseThrow();
            var use = uses.findBySessionIdAndPlayerId(gameId, owner).orElseThrow();
            commands.insert(GamePresentationCommand.phoneFriend(game, new UUID(0, 3), use)); games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void laterDisablePreservesOriginalContentBindingAndCallerRollbackRemovesNewUseAndReceiptTogether() {
        active(false); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            save(new UUID(0, 2), usedAt); tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
        save(new UUID(0, 2), usedAt);
        var useRows = jdbc.queryForList("SELECT * FROM game_phone_friend_uses WHERE session_id=?", gameId);
        var receipts = jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            entities.find(AdvisorResponse.class, responses.getFirst()).disable(usedAt.plusSeconds(1));
            entities.find(Advisor.class, advisor).changeEnabled(false, usedAt.plusSeconds(1));
        });
        assertThat(jdbc.queryForList("SELECT * FROM game_phone_friend_uses WHERE session_id=?", gameId)).isEqualTo(useRows);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId)).isEqualTo(receipts);
        assertThat(jdbc.queryForObject("SELECT content_text FROM advisor_responses WHERE id=?", String.class, responses.getFirst()))
                .isEqualTo("Approved original wrong suggestion");
    }
}
