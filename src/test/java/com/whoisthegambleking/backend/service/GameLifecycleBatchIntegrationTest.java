package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.GameLifecycleScheduling;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.projection.GameLifecycleCandidate;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Real discovery/commits and transaction isolation with the shared guarded H2 context; runner stays off. */
class GameLifecycleBatchIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameLifecycleBatchService batches;
    @Autowired private ApplicationContext context;
    private UUID ruleId;
    private long category;
    private long subcategory;
    private final List<Long> questionIds = new ArrayList<>();
    private final List<Owned> runs = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();

    private record Owned(UUID id, UUID playerId) {}

    @BeforeEach void committedFixtures() {
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(500L, false)), 10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F26_5_BATCH')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F26_5_BATCH'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 3; number++) {
            String source = "F26_5_BATCH_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, timestamp(NOW), timestamp(NOW));
            long id = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(id);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth','B','Fixture explanation',?,?,?)
                    """, version, id, number, category, subcategory, "batch_" + number, "a".repeat(64), timestamp(NOW));
            selected.add(new QuestionSelectionCandidate(id, version, 1, number, subcategory, "batch_" + number));
        }
    }

    private OffsetDateTime timestamp(Instant instant) { return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC); }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (var run : runs) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", run.id());
            jdbc.update("DELETE FROM game_answers WHERE session_id=?", run.id());
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,
                        inactivity_expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,result=NULL,finished_at=NULL WHERE id=?
                    """, run.id());
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", run.id());
            jdbc.update("DELETE FROM game_sessions WHERE id=?", run.id());
        }
        for (long id : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", id);
            jdbc.update("DELETE FROM questions WHERE id=?", id);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private Owned create(boolean timed) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Batch fixture", AvatarCode.AVATAR_01, NOW.minusSeconds(1000));
            entities.persist(player);
            var game = new GameSession(player, entities.getReference(GameRuleSet.class, ruleId),
                    timed, UUID.randomUUID(), selected, NOW.minusSeconds(1000));
            var run = new Owned(game.getId(), player.getId()); runs.add(run);
            games.insert(game); games.flush(); return run;
        });
    }

    private void present(Owned run, Instant at) {
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                games.lockCurrentByIdAndPlayerId(run.id(), run.playerId()).orElseThrow().present(1, at, at.plusSeconds(10)));
    }

    private void activate(Owned run, Instant at) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(run.id(), run.playerId()).orElseThrow();
            game.present(1, at, at.plusSeconds(10));
            game.startAnswering(at.plusSeconds(2), game.isTimerEnabled() ? at.plusSeconds(32) : null);
        });
    }

    private void answer(Owned run, boolean correct, Instant at) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(run.id(), run.playerId()).orElseThrow();
            var answer = new GameAnswer(game, correct ? "B" : "A", "B",
                    correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG,
                    correct ? 100 : 0, correct ? 100 : 0, false, at);
            answers.insert(answer); game.applyAnswer(answer); games.flush();
            commands.insert(new GamePresentationCommand(game, UUID.randomUUID(), answer)); games.flush();
        });
    }

    private GameSession reload(Owned run) {
        return new TransactionTemplate(transactions).execute(tx -> games.findByIdAndPlayerId(run.id(), run.playerId()).orElseThrow());
    }

    private GameLifecycleCandidate candidate(Owned run, Instant due) {
        return new GameLifecycleCandidate(run.id(), run.playerId(), due);
    }

    @Test void discoveryIsInclusiveBoundedAndOrderedWithoutLoadingOrChangingOtherStates() {
        assertThat(context.getBeansOfType(GameLifecycleScheduling.class)).isEmpty();
        assertThat(context.getEnvironment().getProperty("app.game-lifecycle.enabled", Boolean.class)).isFalse();
        var timedPresentation = create(true); present(timedPresentation, NOW.minusSeconds(10));
        var untimedPresentation = create(false); present(untimedPresentation, NOW.minusSeconds(15));
        var timedAnswer = create(true); activate(timedAnswer, NOW.minusSeconds(32));
        var timedIdle = create(true); activate(timedIdle, NOW.minusSeconds(125)); answer(timedIdle, true, NOW.minusSeconds(120));
        var untimedIdle = create(false); activate(untimedIdle, NOW.minusSeconds(125)); answer(untimedIdle, true, NOW.minusSeconds(120));
        var futurePresentation = create(true); present(futurePresentation, NOW);
        var futureAnswer = create(true); activate(futureAnswer, NOW);
        var futureIdle = create(false); activate(futureIdle, NOW.minusSeconds(124)); answer(futureIdle, true, NOW.minusSeconds(119));
        var unlimited = create(false); activate(unlimited, NOW.minusSeconds(500));
        create(true); // CREATED has no automatic clock.
        var released = create(true); jdbc.update("UPDATE game_sessions SET active_player_id=NULL WHERE id=?", released.id());
        var terminal = create(true); activate(terminal, NOW.minusSeconds(20)); answer(terminal, false, NOW.minusSeconds(15));
        var expected = List.of(candidate(timedPresentation, NOW), candidate(untimedPresentation, NOW.minusSeconds(5)),
                candidate(timedAnswer, NOW), candidate(timedIdle, NOW), candidate(untimedIdle, NOW)).stream()
                .sorted(Comparator.comparing(GameLifecycleCandidate::dueAt).thenComparing(GameLifecycleCandidate::sessionId)).toList();
        var before = snapshot();
        var history = jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
        assertThat(games.findDueLifecycleCandidates(NOW, 100)).containsExactlyElementsOf(expected);
        assertThat(games.findDueLifecycleCandidates(NOW, 2)).containsExactlyElementsOf(expected.subList(0, 2));
        assertThat(games.findDueLifecycleCandidates(NOW.minusNanos(1000), 100))
                .containsExactly(candidate(untimedPresentation, NOW.minusSeconds(5)));
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"")).isEqualTo(history);
    }

    @Test void mixedBatchCommitsSavedTimingAndGuaranteesWithoutAnyLiveAuthSession() {
        var lateTimed = create(true); present(lateTimed, NOW.minusSeconds(50));
        var lateUntimed = create(false); present(lateUntimed, NOW.minusSeconds(50));
        var activeTimed = create(true); activate(activeTimed, NOW.minusSeconds(32));
        var timedIdle = create(true); activate(timedIdle, NOW.minusSeconds(130)); answer(timedIdle, true, NOW.minusSeconds(125));
        var untimedIdle = create(false); activate(untimedIdle, NOW.minusSeconds(130)); answer(untimedIdle, true, NOW.minusSeconds(125));
        var unlimited = create(false); activate(unlimited, NOW.minusSeconds(500));
        var before = snapshot();
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(5, 5, 0));
        assertThat(reload(lateTimed).getResult()).isEqualTo(GameSessionResult.LOST);
        assertThat(reload(lateTimed).getFinishedAt()).isEqualTo(NOW.minusSeconds(10));
        assertThat(reload(activeTimed).getFinishedAt()).isEqualTo(NOW);
        assertThat(reload(lateUntimed).getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(reload(lateUntimed).getAnswerStartedAt()).isEqualTo(NOW.minusSeconds(40));
        assertThat(reload(lateUntimed).getExpiresAt()).isNull();
        for (var run : List.of(timedIdle, untimedIdle)) {
            var game = reload(run);
            assertThat(game.getResult()).isEqualTo(GameSessionResult.INACTIVITY);
            assertThat(game.getFinishedAt()).isEqualTo(NOW.minusSeconds(5));
            assertThat(game.getLastAnsweredAt()).isEqualTo(NOW.minusSeconds(125));
            assertThat(game.getScore()).isEqualTo(100); assertThat(game.getActivePlayerId()).isNull();
        }
        assertThat(reload(unlimited).getActivePlayerId()).isEqualTo(unlimited.playerId());
        assertThat(reload(unlimited).getInactivityExpiresAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM auth_sessions", Integer.class)).isZero();
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_SESSIONS", "GAME_ANSWERS").contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        assertThat(after.get("GAME_ANSWERS")).containsAll(before.get("GAME_ANSWERS"));
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
        assertThat(snapshot()).isEqualTo(after);
    }

    @Test void boundedBatchesDrainBacklogInStableIdOrderAcrossTicks() {
        for (int n = 0; n < 3; n++) { var run = create(true); activate(run, NOW.minusSeconds(32)); }
        var candidates = games.findDueLifecycleCandidates(NOW, 3);
        var batch = new GameLifecycleBatchService(games, reconciliation, Clock.fixed(NOW, ZoneOffset.UTC), 2);
        assertThat(batch.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(2, 2, 0));
        for (int n = 0; n < candidates.size(); n++) {
            assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, candidates.get(n).sessionId()))
                    .isEqualTo(n < 2 ? "FINISHED" : "QUESTION_ACTIVE");
        }
        assertThat(batch.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        assertThat(batch.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(0, 0, 0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers", Integer.class)).isEqualTo(3);
    }

    @Test void rejectedMiddleSessionRollsBackAloneWhileEarlierAndLaterSessionsCommitAndRetrySucceeds() {
        var first = create(true); activate(first, NOW.minusSeconds(62));
        var failed = create(true); activate(failed, NOW.minusSeconds(52));
        var last = create(true); activate(last, NOW.minusSeconds(42));
        var failedBefore = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", failed.id());
        jdbc.execute("ALTER TABLE game_answers ADD CONSTRAINT test_batch_failure CHECK(session_id <> UUID '" + failed.id() + "')");
        try {
            assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(3, 2, 1));
            assertThat(reload(first).getResult()).isEqualTo(GameSessionResult.LOST);
            assertThat(reload(last).getResult()).isEqualTo(GameSessionResult.LOST);
            assertThat(jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", failed.id())).isEqualTo(failedBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, failed.id())).isZero();
        } finally { jdbc.execute("ALTER TABLE game_answers DROP CONSTRAINT test_batch_failure"); }
        assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        assertThat(reload(failed).getResult()).isEqualTo(GameSessionResult.LOST);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers", Integer.class)).isEqualTo(3);
    }

    @Test void processingUsesFreshWorkerClockInsteadOfReusingDiscoveryCutoff() {
        var run = create(true); present(run, NOW.minusSeconds(50));
        var batch = new GameLifecycleBatchService(games, reconciliation, Clock.fixed(NOW.minusSeconds(40), ZoneOffset.UTC), 1);
        assertThat(batch.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        assertThat(reload(run).getResult()).isEqualTo(GameSessionResult.LOST);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var answer = answers.findBySessionIdAndQuestionNumberAndPlayerId(run.id(), 1, run.playerId()).orElseThrow();
            assertThat(answer.getAnsweredAt()).isEqualTo(NOW.minusSeconds(10));
            assertThat(answer.getRecordedAt()).isEqualTo(NOW);
            assertThat(answer.getId().version()).isEqualTo(7);
            assertThat(answer.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        });
    }

    @Test void batchSuspendsCallerTransactionSoItsRollbackCannotUndoPerSessionCommit() {
        var run = create(true); activate(run, NOW.minusSeconds(32));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(batches.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
            assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, run.id())).isEqualTo("LOST");
            tx.setRollbackOnly();
        });
        assertThat(reload(run).getResult()).isEqualTo(GameSessionResult.LOST);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, run.id())).isEqualTo(1);
    }

    @Test void candidateFinalizedAfterDiscoveryIsRecheckedAndDoesNotGetAnotherAnswer() {
        var run = create(true); activate(run, NOW.minusSeconds(32));
        var discovery = mock(GameSessionRepository.class);
        when(discovery.findDueLifecycleCandidates(any(Instant.class), anyInt())).thenAnswer(call -> {
            var candidates = games.findDueLifecycleCandidates(NOW, 1);
            answer(run, true, NOW.minusSeconds(1)); // A real commit between discovery and processing.
            return candidates;
        });
        var batch = new GameLifecycleBatchService(discovery, reconciliation, Clock.fixed(NOW, ZoneOffset.UTC), 1);
        assertThat(batch.runBatch()).isEqualTo(new GameLifecycleBatchService.Result(1, 1, 0));
        assertThat(reload(run).getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(reload(run).getScore()).isEqualTo(100);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, run.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT outcome FROM game_answers WHERE session_id=?", String.class, run.id())).isEqualTo("CORRECT");
    }
}
