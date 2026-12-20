package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameExitMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

/** Authorized exit commits/reconciliation/replay and bounded observed H2 contention, without HTTP. */
class GameExitIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository audiences;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GameFiftyFiftyUseRepository fiftyFiftyUses;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameExitService exits;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameStoppingService stopping;
    @Autowired private GameAbandonmentService abandonment;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameExitMapper mapper;
    @Autowired private GameAnswerMapper answerMapper;
    @Autowired private GameScoringService scoring;
    private PlayerPrincipal principal;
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
            var family = new AuthSession(first, PrincipalType.GUEST, NOW, NOW.plusSeconds(300000));
            entities.persist(family);
            principal = new PlayerPrincipal(playerId, PrincipalType.GUEST, null, family.getId(), null);
        });
        ruleId = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(3, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false),
                        new GameRuleRequest.Level(500L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F27_5_SERVICE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F27_5_SERVICE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 3; number++) {
            String source = "F27_5_SERVICE_" + number;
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

    private GameExitService service(Clock clock) {
        return new GameExitService(identities, families, credentials, games, commands, stopping, abandonment,
                reconciliation, mapper, clock);
    }

    private GameSessionResultSnapshot exitAt(Instant at, UUID game, UUID request, boolean stop) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var service = service(Clock.fixed(at, ZoneOffset.UTC));
            return stop ? service.stop(principal, game, request) : service.abandon(principal, game, request);
        });
    }

    private GameSessionResultSnapshot resultAt(Instant at, UUID game) {
        return new TransactionTemplate(transactions).execute(tx -> service(Clock.fixed(at, ZoneOffset.UTC)).result(principal, game));
    }

    private void error(Runnable work, ErrorCode expected) {
        var before = snapshot();
        assertThat(catchThrowableOfType(AppException.class, work::run).getErrorCode()).isEqualTo(expected);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void proxiedCreatedExitCommitsAndReplaySurvivesNewActiveRunButStillRequiresCurrentAuthorization() {
        UUID id = create(playerId, false); UUID request = new UUID(0, 90);
        var first = exits.abandon(principal, id, request);
        assertThat(first.result()).isEqualTo(GameSessionResult.ABANDONED);
        assertThat(first.questionNumber()).isNull(); assertThat(first.score()).isZero();
        UUID next = new TransactionTemplate(transactions).execute(tx -> {
            var game = new GameSession(entities.getReference(Player.class, playerId), entities.getReference(GameRuleSet.class, ruleId),
                    true, new UUID(0, 2), selected, NOW);
            gameIds.add(game.getId()); games.insert(game); return game.getId();
        });
        var before = snapshot();
        assertThat(exits.abandon(principal, id, request)).isEqualTo(first);
        assertThat(exits.result(principal, id)).isEqualTo(first);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, next)).isEqualTo(playerId);
        error(() -> exits.stop(principal, id, request), ErrorCode.REQUEST_ID_CONFLICT);
        error(() -> exits.abandon(principal, id, new UUID(0, 91)), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        error(() -> exits.abandon(null, id, request), ErrorCode.UNAUTHENTICATED);
        UUID foreign = create(otherPlayerId, true);
        error(() -> exits.result(principal, foreign), ErrorCode.GAME_SESSION_NOT_FOUND);
        jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp(NOW), principal.authSessionId());
        error(() -> exits.abandon(principal, id, request), ErrorCode.UNAUTHENTICATED);
        error(() -> exits.result(principal, id), ErrorCode.UNAUTHENTICATED);
    }

    @Test void linkedAccountCanExitButPersistedAccountLockRejectsReplayAndResult() {
        var member = new TransactionTemplate(transactions).execute(tx -> {
            var account = new Account("exit-member@example.test", "fixture-hash",
                    AccountRole.PLAYER, NOW);
            entities.persist(account);
            var player = entities.find(Player.class, playerId); player.linkAccount(account, NOW);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(300000));
            entities.persist(family);
            return new PlayerPrincipal(playerId, PrincipalType.ACCOUNT, account.getId(), family.getId(), account.getRole());
        });
        UUID id = create(playerId, true); UUID request = new UUID(0, 95);
        assertThat(exits.abandon(member, id, request).result()).isEqualTo(GameSessionResult.ABANDONED);
        jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", member.accountId());
        error(() -> exits.abandon(member, id, request), ErrorCode.FORBIDDEN);
        error(() -> exits.result(member, id), ErrorCode.FORBIDDEN);
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void betweenQuestionExitCommitsPayoutAndOriginalReceiptWithoutChangingAnswers(boolean stop, boolean timed) {
        UUID id = between(timed); UUID request = new UUID(0, 30); var before = snapshot();
        var result = exitAt(NOW.plusSeconds(100).plusNanos(123456789), id, request, stop);
        assertThat(result.result()).isEqualTo(stop ? GameSessionResult.STOPPED : GameSessionResult.ABANDONED);
        assertThat(result.score()).isEqualTo(stop ? 300 : 100); assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.timerEnabled()).isEqualTo(timed); assertThat(result.ruleSetId()).isEqualTo(ruleId);
        assertThat(result.lastAnsweredAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(result.finishedAt()).isEqualTo(NOW.plusSeconds(100).plusNanos(123456000));
        assertThat(snapshot().get("GAME_ANSWERS")).isEqualTo(before.get("GAME_ANSWERS"));
        assertThat(snapshot().get("GAME_PRESENTATION_COMMANDS")).containsAll(before.get("GAME_PRESENTATION_COMMANDS"));
        var after = snapshot();
        assertThat(exitAt(NOW.plusSeconds(200), id, request, stop)).isEqualTo(result);
        assertThat(resultAt(NOW.plusSeconds(200), id)).isEqualTo(result);
        assertThat(snapshot()).isEqualTo(after);
        error(() -> exitAt(NOW.plusSeconds(200), id, new UUID(0, 12), stop), ErrorCode.REQUEST_ID_CONFLICT);
    }

    @ParameterizedTest @ValueSource(strings = {"PRESENTING_TIMED", "DUE_TIMED", "DUE_UNTIMED", "LONG_UNTIMED"})
    void abandonmentUsesReconciledPhaseAndPreservesBoundedPresentationOrUntimedNoExpiry(String state) {
        boolean timed = state.endsWith("TIMED") && !state.endsWith("UNTIMED");
        UUID id = create(playerId, timed);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            game.present(1, NOW, NOW.plusSeconds(10));
            if (state.equals("LONG_UNTIMED")) game.startAnswering(NOW, null);
        });
        long seconds = state.equals("LONG_UNTIMED") ? 172800 : state.startsWith("DUE") ? 11 : 5;
        var result = exitAt(NOW.plusSeconds(seconds), id, new UUID(0, 40), false);
        assertThat(result.result()).isEqualTo(GameSessionResult.ABANDONED); assertThat(result.score()).isZero();
        var saved = jdbc.queryForMap("SELECT * FROM game_presentation_commands WHERE session_id=?", id);
        assertThat(saved.get("EXIT_FROM_PHASE")).isEqualTo(state.equals("PRESENTING_TIMED") ? "PRESENTING" : "QUESTION_ACTIVE");
        assertThat(saved.get("EXPIRES_AT")).isEqualTo(state.equals("DUE_TIMED") ? timestamp(NOW.plusSeconds(40)) : null);
        assertThat(saved.get("ANSWER_STARTED_AT")).isEqualTo(state.startsWith("DUE") ? timestamp(NOW.plusSeconds(10))
                : state.equals("LONG_UNTIMED") ? timestamp(NOW) : null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isZero();
    }

    @ParameterizedTest @ValueSource(strings = {"TIMEOUT", "PRESENTATION_TIMEOUT", "IDLE_STOP", "IDLE_ABANDON"})
    void dueTerminalRejectsExitWithCompleteRollbackThenOwnedResultCommitsActualLifecycle(String event) {
        boolean idle = event.startsWith("IDLE");
        UUID id = idle ? between(false) : create(playerId, true);
        if (!idle) new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
            game.present(1, NOW, NOW.plusSeconds(10));
            if (event.equals("TIMEOUT")) game.startAnswering(NOW, NOW.plusSeconds(30));
        });
        var at = NOW.plusSeconds(idle ? 130 : event.equals("TIMEOUT") ? 30 : 40);
        error(() -> exitAt(at, id, new UUID(0, 50), event.equals("IDLE_STOP")), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        var result = resultAt(at, id);
        assertThat(result.result()).isEqualTo(idle ? GameSessionResult.INACTIVITY : GameSessionResult.LOST);
        assertThat(result.score()).isEqualTo(idle ? 100 : 0); assertThat(result.finishedAt()).isEqualTo(at);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND action IN ('STOP','ABANDON')", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(idle ? 2 : 1);
        var terminal = snapshot(); assertThat(resultAt(at.plusSeconds(1), id)).isEqualTo(result);
        assertThat(snapshot()).isEqualTo(terminal);
    }

    @Test void unfinishedResultIsRejectedWithoutWritesAndFailedOuterWriteRollsBackProxiedExitAndReceipt() {
        UUID id = create(playerId, true);
        error(() -> exits.result(principal, id), ErrorCode.GAME_SESSION_STATE_CONFLICT);
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            exits.abandon(principal, id, new UUID(0, 60));
            jdbc.update("INSERT INTO game_presentation_commands SELECT * FROM game_presentation_commands WHERE session_id=?", id);
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    private Object attempt(UUID id, UUID request, boolean stop) {
        try { return exitAt(NOW.plusSeconds(100), id, request, stop); }
        catch (AppException error) { return error.getErrorCode(); }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void competingExitsProduceOneReceiptAndReplayOrStateConflictAfterObservedPlayerWait(boolean sameRequest) throws Exception {
        UUID id = between(true); UUID request = new UUID(0, 70);
        var outcomes = contend(playerId, List.of(() -> attempt(id, request, true),
                () -> attempt(id, sameRequest ? request : new UUID(0, 71), sameRequest)));
        if (sameRequest) {
            assertThat(outcomes.getFirst()).isInstanceOf(GameSessionResultSnapshot.class);
            assertThat(outcomes.getLast()).isEqualTo(outcomes.getFirst());
        } else {
            assertThat(outcomes).filteredOn(value -> value instanceof GameSessionResultSnapshot).hasSize(1);
            assertThat(outcomes).contains(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND action IN ('STOP','ABANDON')", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, id)).isEqualTo(2);
    }

    @Test void clockIsSampledAfterObservedPlayerWaitAndCannotBackdateAnExitBeforeIdleExpiry() throws Exception {
        UUID id = between(true); var now = new AtomicReference<>(NOW.plusSeconds(100));
        Clock clock = new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId zone) { return this; }
            public Instant instant() { return now.get(); }
        };
        var executor = Executors.newSingleThreadExecutor();
        var waiting = new AtomicReference<java.util.concurrent.Future<ErrorCode>>();
        var before = snapshot();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                identities.lock(principal);
                waiting.set(executor.submit(() -> {
                    var error = catchThrowableOfType(AppException.class, () -> new TransactionTemplate(transactions).executeWithoutResult(other ->
                            service(clock).stop(principal, id, new UUID(0, 80))));
                    return error.getErrorCode();
                }));
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isGreaterThanOrEqualTo(1));
                now.set(NOW.plusSeconds(130));
            });
            assertThat(waiting.get().get(5, TimeUnit.SECONDS)).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
    private GameAnswerResponse submitCandidate(UUID id, UUID request, int number, String option) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var service = new GameAnswerService(identities, families, credentials, games, commands, answers, fiftyFiftyUses, audiences,
                    scoring, answerMapper, reconciliation, Clock.fixed(NOW.plusSeconds(20), ZoneOffset.UTC));
            return service.submit(principal, id, request, number, option);
        });
    }

    /** Force both serialization orders: first flushes while second is observed waiting on its player lock. */
    private List<Object> overlapInOrder(Supplier<Object> firstCommand, Supplier<Object> secondCommand) throws Exception {
        return overlapInOrder(firstCommand, secondCommand, false);
    }

    private List<Object> overlapInOrder(Supplier<Object> firstCommand, Supplier<Object> secondCommand,
            boolean rollbackFirst) throws Exception {
        var flushed = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                var result = firstCommand.get(); games.flush(); flushed.countDown();
                try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
                if (rollbackFirst) tx.setRollbackOnly();
                return result;
            }));
            assertThat(flushed.await(5, TimeUnit.SECONDS)).isTrue();
            var second = executor.submit(() -> {
                try { return secondCommand.get(); }
                catch (AppException error) { return error.getErrorCode(); }
            });
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            release.countDown();
            return List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest @CsvSource({"CORRECT,true,true", "CORRECT,true,false", "CORRECT,false,true", "CORRECT,false,false",
            "WRONG,true,true", "WRONG,true,false", "FINAL,false,true", "FINAL,false,false"})
    void abandonAndAnswerRespectEachObservedSerializationOrderAndKeepOnlyLegitimateHistory(
            String scenario, boolean timed, boolean answerFirst) throws Exception {
        boolean finalAnswer = scenario.equals("FINAL");
        boolean nonfinalCorrect = scenario.equals("CORRECT");
        UUID id;
        if (finalAnswer) {
            id = between(timed); activate(id, timed, 3, NOW.plusSeconds(11));
        } else {
            id = create(playerId, timed); activate(id, timed, 1, NOW.plusSeconds(1));
            correct(id, 1, 100, NOW.plusSeconds(5)); activate(id, timed, 2, NOW.plusSeconds(6));
        }
        int number = finalAnswer ? 3 : 2;
        String option = scenario.equals("WRONG") ? "A" : "B";
        UUID answerRequest = new UUID(0, 100); UUID abandonRequest = new UUID(0, 101);
        var before = snapshot();
        var prior = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", id);
        Supplier<Object> answer = () -> submitCandidate(id, answerRequest, number, option);
        Supplier<Object> abandon = () -> exitAt(NOW.plusSeconds(20), id, abandonRequest, false);
        var outcomes = overlapInOrder(answerFirst ? answer : abandon, answerFirst ? abandon : answer);

        var expectedResult = answerFirst && !nonfinalCorrect
                ? finalAnswer ? GameSessionResult.WON : GameSessionResult.LOST : GameSessionResult.ABANDONED;
        long expectedScore = answerFirst && finalAnswer ? 500 : 100;
        var result = resultAt(NOW.plusSeconds(21), id);
        assertThat(result.result()).isEqualTo(expectedResult);
        assertThat(result.score()).isEqualTo(expectedScore); assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(result.finishedAt()).isEqualTo(NOW.plusSeconds(20));
        assertThat(result.lastAnsweredAt()).isEqualTo(answerFirst ? NOW.plusSeconds(20)
                : finalAnswer ? NOW.plusSeconds(10) : NOW.plusSeconds(5));
        assertThat(result.questionNumber()).isEqualTo(number);
        assertThat(result.ruleSetId()).isEqualTo(ruleId);
        var root = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", id);
        assertThat(root.get("PHASE")).isEqualTo("FINISHED"); assertThat(root.get("ACTIVE_PLAYER_ID")).isNull();
        for (String column : List.of("RULE_SET_ID", "TIMER_ENABLED", "CURRENT_QUESTION_NUMBER", "PRESENTED_AT",
                "PRESENTATION_EXPIRES_AT", "ANSWER_STARTED_AT", "EXPIRES_AT", "CREATED_AT", "CREATE_REQUEST_ID")) {
            assertThat(root.get(column)).as(column).isEqualTo(prior.get(column));
        }
        assertThat(root.get("INACTIVITY_EXPIRES_AT")).isEqualTo(answerFirst && nonfinalCorrect
                ? timestamp(NOW.plusSeconds(140)) : null);
        boolean bothSucceed = answerFirst && nonfinalCorrect;
        if (bothSucceed) {
            assertThat(outcomes.getFirst()).isInstanceOf(GameAnswerResponse.class);
            assertThat(outcomes.getLast()).isInstanceOf(GameSessionResultSnapshot.class);
            var originalAnswer = (GameAnswerResponse) outcomes.getFirst();
            assertThat(originalAnswer.score()).isEqualTo(300);
            assertThat(originalAnswer.phase().name()).isEqualTo("BETWEEN_QUESTIONS");
            assertThat(originalAnswer.won()).isFalse();
        } else {
            assertThat(outcomes.getLast()).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        if (answerFirst) {
            var savedAnswer = jdbc.queryForMap("SELECT * FROM game_answers WHERE session_id=? AND question_number=?", id, number);
            assertThat(savedAnswer.get("SELECTED_OPTION")).isEqualTo(option);
            assertThat(savedAnswer.get("OUTCOME")).isEqualTo(scenario.equals("WRONG") ? "WRONG" : "CORRECT");
            assertThat(savedAnswer.get("ANSWERED_AT")).isEqualTo(timestamp(NOW.plusSeconds(20)));
            assertThat(savedAnswer.get("SCORE")).isEqualTo(finalAnswer ? 500L : nonfinalCorrect ? 300L : 100L);
            assertThat(((GameAnswerResponse) outcomes.getFirst()).won()).isEqualTo(finalAnswer);
        } else {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=? AND question_number=?", Integer.class, id, number)).isZero();
            assertThat(((GameSessionResultSnapshot) outcomes.getFirst()).result()).isEqualTo(GameSessionResult.ABANDONED);
        }
        var after = snapshot();
        assertThat(after.get("GAME_ANSWERS")).hasSize(before.get("GAME_ANSWERS").size() + (answerFirst ? 1 : 0))
                .containsAll(before.get("GAME_ANSWERS"));
        assertThat(after.get("GAME_PRESENTATION_COMMANDS")).hasSize(before.get("GAME_PRESENTATION_COMMANDS").size() + (bothSucceed ? 2 : 1))
                .containsAll(before.get("GAME_PRESENTATION_COMMANDS"));
        before.forEach((table, rows) -> {
            if (!List.of("GAME_SESSIONS", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
        // Successful answer replay stays at its original result even when abandonment subsequently reduced the root payout.
        if (answerFirst) assertThat(submitCandidate(id, answerRequest, number, option)).isEqualTo(outcomes.getFirst());
        if (!answerFirst || nonfinalCorrect) {
            assertThat(exitAt(NOW.plusSeconds(21), id, abandonRequest, false))
                    .isEqualTo(answerFirst ? outcomes.getLast() : outcomes.getFirst());
        }
        assertThat(snapshot()).isEqualTo(after);
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void waitingCommandRecoversFromFlushedTerminalRollbackAndClaimsTheUnreservedRequestId(
            boolean answerRollsBack, boolean timed) throws Exception {
        UUID id = between(timed); activate(id, timed, 3, NOW.plusSeconds(11));
        UUID sharedRequest = new UUID(0, 200);
        var before = snapshot();
        var priorRoot = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", id);
        var rolledBackReceipt = new AtomicReference<UUID>();
        var rolledBackAnswer = new AtomicReference<UUID>();
        Supplier<Object> answer = () -> submitCandidate(id, sharedRequest, 3, "B");
        Supplier<Object> abandon = () -> exitAt(NOW.plusSeconds(20), id, sharedRequest, false);
        Supplier<Object> first = () -> {
            Object result = answerRollsBack ? answer.get() : abandon.get();
            rolledBackReceipt.set(jdbc.queryForObject("SELECT id FROM game_presentation_commands WHERE session_id=? AND request_id=?",
                    UUID.class, id, sharedRequest));
            if (answerRollsBack) rolledBackAnswer.set(jdbc.queryForObject(
                    "SELECT id FROM game_answers WHERE session_id=? AND question_number=3", UUID.class, id));
            return result;
        };
        var outcomes = overlapInOrder(first, answerRollsBack ? abandon : answer, true);

        var result = resultAt(NOW.plusSeconds(21), id);
        assertThat(result.result()).isEqualTo(answerRollsBack ? GameSessionResult.ABANDONED : GameSessionResult.WON);
        assertThat(result.score()).isEqualTo(answerRollsBack ? 100 : 500);
        assertThat(result.guaranteedScore()).isEqualTo(100);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(result.questionNumber()).isEqualTo(3); assertThat(result.ruleSetId()).isEqualTo(ruleId);
        assertThat(result.finishedAt()).isEqualTo(NOW.plusSeconds(20));
        assertThat(result.lastAnsweredAt()).isEqualTo(NOW.plusSeconds(answerRollsBack ? 10 : 20));
        var root = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", id);
        assertThat(root.get("PHASE")).isEqualTo("FINISHED"); assertThat(root.get("ACTIVE_PLAYER_ID")).isNull();
        assertThat(root.get("INACTIVITY_EXPIRES_AT")).isNull();
        for (String column : List.of("RULE_SET_ID", "TIMER_ENABLED", "CURRENT_QUESTION_NUMBER", "PRESENTED_AT",
                "PRESENTATION_EXPIRES_AT", "ANSWER_STARTED_AT", "EXPIRES_AT", "CREATED_AT", "CREATE_REQUEST_ID")) {
            assertThat(root.get(column)).as(column).isEqualTo(priorRoot.get(column));
        }
        var receipt = jdbc.queryForMap("SELECT * FROM game_presentation_commands WHERE session_id=? AND request_id=?", id, sharedRequest);
        assertThat(receipt.get("ID")).isNotEqualTo(rolledBackReceipt.get());
        assertThat(receipt.get("ACTION")).isEqualTo(answerRollsBack ? "ABANDON" : "SUBMIT_ANSWER");
        assertThat(receipt.get("RECORDED_AT")).isEqualTo(timestamp(NOW.plusSeconds(20)));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE id=?", Integer.class, rolledBackReceipt.get())).isZero();
        if (answerRollsBack) {
            assertThat(((GameAnswerResponse) outcomes.getFirst()).won()).isTrue(); // Only an uncommitted result.
            assertThat(((GameSessionResultSnapshot) outcomes.getLast()).result()).isEqualTo(GameSessionResult.ABANDONED);
            assertThat(receipt.get("ANSWER_ID")).isNull(); assertThat(receipt.get("LAST_ANSWERED_AT")).isEqualTo(timestamp(NOW.plusSeconds(10)));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE id=?", Integer.class, rolledBackAnswer.get())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=? AND question_number=3", Integer.class, id)).isZero();
        } else {
            assertThat(((GameSessionResultSnapshot) outcomes.getFirst()).result()).isEqualTo(GameSessionResult.ABANDONED);
            var winner = (GameAnswerResponse) outcomes.getLast();
            assertThat(winner.won()).isTrue(); assertThat(winner.score()).isEqualTo(500);
            var saved = jdbc.queryForMap("SELECT * FROM game_answers WHERE session_id=? AND question_number=3", id);
            assertThat(saved.get("OUTCOME")).isEqualTo("CORRECT"); assertThat(saved.get("SELECTED_OPTION")).isEqualTo("B");
            assertThat(saved.get("WON")).isEqualTo(true); assertThat(saved.get("SCORE")).isEqualTo(500L);
            assertThat(saved.get("ANSWERED_AT")).isEqualTo(timestamp(NOW.plusSeconds(20)));
            assertThat(receipt.get("ANSWER_ID")).isEqualTo(saved.get("ID"));
            assertThat(receipt.get("RESULT")).isNull(); // No rolled-back exit snapshot on the answer receipt.
        }
        var after = snapshot();
        assertThat(after.get("GAME_ANSWERS")).hasSize(before.get("GAME_ANSWERS").size() + (answerRollsBack ? 0 : 1))
                .containsAll(before.get("GAME_ANSWERS"));
        assertThat(after.get("GAME_PRESENTATION_COMMANDS")).hasSize(before.get("GAME_PRESENTATION_COMMANDS").size() + 1)
                .containsAll(before.get("GAME_PRESENTATION_COMMANDS"));
        before.forEach((table, rows) -> {
            if (!List.of("GAME_SESSIONS", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS").contains(table)) {
                assertThat(after.get(table)).as(table).isEqualTo(rows);
            }
        });
        assertThat((answerRollsBack ? abandon : answer).get()).isEqualTo(outcomes.getLast());
        assertThat(snapshot()).isEqualTo(after);
        // Rollback freed the ID, but the committed second action now owns it and rejects the other payload.
        error(() -> { if (answerRollsBack) answer.get(); else abandon.get(); }, ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(snapshot()).isEqualTo(after);
    }

}
