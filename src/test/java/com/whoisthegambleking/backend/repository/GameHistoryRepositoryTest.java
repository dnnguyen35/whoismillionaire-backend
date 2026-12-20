package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real metadata projection/filter/order boundary; caller authentication is F37.2. */
class GameHistoryRepositoryTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(1000);
    @Autowired private GameSessionRepository games;
    private UUID owner;
    private UUID other;
    private UUID rule;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final List<UUID> sessions = new ArrayList<>();
    private final List<GameSessionResultSnapshot> expected = new ArrayList<>();

    @BeforeEach void fixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var player = new Player("History guest", AvatarCode.AVATAR_01, BASE);
            var foreign = new Player("Other history", AvatarCode.AVATAR_02, BASE);
            entities.persist(player); entities.persist(foreign); owner = player.getId(); other = foreign.getId();
            var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                    10, 120, true, true, true), BASE);
            entities.persist(rules); rule = rules.getId();
        });
        jdbc.update("INSERT INTO categories(code) VALUES ('F37_1_HISTORY')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F37_1_HISTORY'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F37_1_HISTORY_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(BASE), time(BASE));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(BASE);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Hidden question','A','B','C','D','B','Hidden explanation',?,?,?)
                    """, version, question, number, category, subcategory, "history_" + number, "a".repeat(64), time(BASE));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "history_" + number));
        }
        expected.add(finished(owner, false, GameSessionResult.ABANDONED, NOW.minusSeconds(50)));
        expected.add(finished(owner, true, GameSessionResult.LOST, NOW.minusSeconds(40)));
        expected.add(finished(owner, false, GameSessionResult.STOPPED, NOW.minusSeconds(30)));
        expected.add(finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(10)));
        expected.add(finished(owner, true, GameSessionResult.INACTIVITY, NOW.minusSeconds(10)));
        finished(other, true, GameSessionResult.WON, NOW.minusSeconds(1));
        expected.sort(Comparator.comparing(GameSessionResultSnapshot::finishedAt)
                .thenComparing(GameSessionResultSnapshot::sessionId).reversed());
    }

    private OffsetDateTime time(Instant instant) { return instant.atOffset(ZoneOffset.UTC); }

    private GameSession create(UUID player, boolean timed, Instant at) {
        var game = new GameSession(entities.getReference(Player.class, player),
                entities.getReference(GameRuleSet.class, rule), timed, new UUID(0, sessions.size() + 1), selected, at);
        sessions.add(game.getId()); games.insert(game); games.flush(); return game;
    }

    private void activate(GameSession game, int number, Instant at) {
        game.present(number, at, at.plusSeconds(10));
        game.startAnswering(at.plusSeconds(1), game.isTimerEnabled() ? at.plusSeconds(31) : null);
        games.flush();
    }

    private void answer(GameSession game, boolean correct, boolean won, Instant at) {
        var answer = new GameAnswer(game, correct ? "B" : "A", "B",
                correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG,
                correct ? (won ? 300 : 100) : 0, correct ? 100 : 0, won, at);
        entities.persist(answer); game.applyAnswer(answer); games.flush();
    }

    private GameSessionResultSnapshot finished(UUID player, boolean timed, GameSessionResult result, Instant end) {
        return new TransactionTemplate(transactions).execute(tx -> {
            Instant start = end.minusSeconds(result == GameSessionResult.INACTIVITY ? 123 : 10);
            var game = create(player, timed, start);
            if (result == GameSessionResult.ABANDONED) game.finishAbandoned(end);
            else {
                activate(game, 1, start);
                if (result == GameSessionResult.LOST) answer(game, false, false, end);
                else {
                    answer(game, true, false, start.plusSeconds(3));
                    switch (result) {
                        case WON -> { activate(game, 2, start.plusSeconds(4)); answer(game, true, true, end); }
                        case STOPPED -> game.finishStopped(end);
                        case INACTIVITY -> game.finishInactivity(game.getInactivityExpiresAt());
                        default -> throw new AssertionError("Unexpected fixture result");
                    }
                }
            }
            games.flush();
            return new GameSessionResultSnapshot(game.getId(), rule, GameMode.CHALLENGE, timed, result,
                    game.getCurrentQuestionNumber(), game.getScore(), game.getGuaranteedScore(), game.getCreatedAt(),
                    game.getLastAnsweredAt(), game.getFinishedAt());
        });
    }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (UUID id : sessions) {
            jdbc.update("DELETE FROM game_answers WHERE session_id=?", id);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id=?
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

    private Page<GameSessionResultSnapshot> page(UUID player, Boolean timed, GameSessionResult result, int page, int size) {
        return new TransactionTemplate(transactions).execute(tx -> games.findHistoryByPlayerId(player, timed, result, page, size));
    }

    @Test void returnsOnlyOwnedFinishedMetadataInStableCompletionOrderWithoutWrites() {
        var before = snapshot(); var result = page(owner, null, null, 0, 20);
        assertThat(result.getContent()).containsExactlyElementsOf(expected);
        assertThat(result.getTotalElements()).isEqualTo(5);
        assertThat(result.getContent()).extracting(GameSessionResultSnapshot::result)
                .containsExactlyInAnyOrder(GameSessionResult.values());
        assertThat(result.getContent().getFirst().finishedAt()).isEqualTo(result.getContent().get(1).finishedAt());
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @CsvSource(value = {"true,NULL,3", "NULL,ABANDONED,1", "false,WON,0", "true,WON,1"}, nullValues = "NULL")
    void optionalFiltersUseTheSameAndPredicatesForContentAndCount(Boolean timed, GameSessionResult filter, int total) {
        var result = page(owner, timed, filter, 0, 2);
        var matching = expected.stream().filter(r -> timed == null || r.timerEnabled() == timed)
                .filter(r -> filter == null || r.result() == filter).toList();
        assertThat(result.getTotalElements()).isEqualTo(total);
        assertThat(result.getContent()).containsExactlyElementsOf(matching.stream().limit(2).toList());
    }

    @Test void pagesKeepTiesStableAndPreserveTotalBeyondTheLastPageAndAtMaximumOffset() {
        var collected = new ArrayList<GameSessionResultSnapshot>();
        for (int index = 0; index < 3; index++) {
            var result = page(owner, null, null, index, 2);
            assertThat(result.getTotalElements()).isEqualTo(5); collected.addAll(result.getContent());
        }
        assertThat(collected).containsExactlyElementsOf(expected).doesNotHaveDuplicates();
        assertThat(page(owner, null, null, 3, 2).getContent()).isEmpty();
        var last = page(owner, null, null, 10000, 100);
        assertThat(last.getContent()).isEmpty(); assertThat(last.getTotalElements()).isEqualTo(5);
        assertThat(last.getPageable().getOffset()).isEqualTo(1000000);
    }

    @ParameterizedTest @EnumSource(value = GameSessionPhase.class,
            names = {"CREATED", "PRESENTING", "QUESTION_ACTIVE", "BETWEEN_QUESTIONS"})
    void activePhasesIncludingOverdueWindowsAreExcludedAndNeverReconciled(GameSessionPhase phase) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = create(owner, true, NOW.minusSeconds(40));
            if (phase == GameSessionPhase.PRESENTING) game.present(1, NOW.minusSeconds(40), NOW.minusSeconds(30));
            if (phase == GameSessionPhase.QUESTION_ACTIVE || phase == GameSessionPhase.BETWEEN_QUESTIONS) {
                activate(game, 1, NOW.minusSeconds(40));
                if (phase == GameSessionPhase.BETWEEN_QUESTIONS) answer(game, true, false, NOW.minusSeconds(37));
            }
        });
        var before = snapshot();
        assertThat(page(owner, null, null, 0, 20).getContent()).containsExactlyElementsOf(expected);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void emptyOwnerHasNoRowsOrForeignTotal() {
        var result = page(new UUID(0, 999), null, null, 0, 20);
        assertThat(result.getContent()).isEmpty(); assertThat(result.getTotalElements()).isZero();
    }

    @Test void linkingTheGuestAccountRetainsHistoryUnderTheSameStablePlayerId() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var account = new Account("history-link@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
            entities.persist(account); entities.find(Player.class, owner).linkAccount(account, NOW);
        });
        var before = snapshot();
        assertThat(page(owner, null, null, 0, 20).getContent()).containsExactlyElementsOf(expected);
        assertThat(snapshot()).isEqualTo(before);
    }

    static Stream<Arguments> invalidCriteria() {
        return Stream.of(Arguments.of(true, 0, 20), Arguments.of(false, -1, 20), Arguments.of(false, 10001, 20),
                Arguments.of(false, 0, 0), Arguments.of(false, 0, 101));
    }

    @ParameterizedTest @MethodSource("invalidCriteria")
    void rejectsOwnerlessOrUnboundedInternalCriteriaWithoutWrites(boolean missingOwner, int page, int size) {
        var before = snapshot();
        assertThatThrownBy(() -> page(missingOwner ? null : owner, null, null, page, size))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
    }
}
