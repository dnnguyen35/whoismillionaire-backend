package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.FiftyFiftyResponse;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.FiftyFiftyMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Bounded observed H2 lock waits with committed state/rollback evidence; no PostgreSQL inference. */
class FiftyFiftyConcurrencyIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PhoneFriendService phoneService;
    @Autowired private ExpertPanelService expertService;
    @Autowired private AudienceService audienceService;
    @Autowired private FiftyFiftyMapper mapper;
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository audiences;
    @Autowired private LoginIdentityRepository players;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameFiftyFiftyUseRepository uses;
    @Autowired private GameAnswerRepository answers;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameScoringService scoring;
    @Autowired private GameAnswerMapper answerMapper;
    @Autowired private GamePresentationMapper presentationMapper;
    @Autowired private GameRuleVersionService versions;
    private PlayerPrincipal principal;
    private UUID rule;
    private UUID gameId;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();

    private PlayerPrincipal actor() {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Fifty member", AvatarCode.AVATAR_01, NOW);
            var account = new Account("fifty-concurrency@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
            entities.persist(account); player.linkAccount(account, NOW); entities.persist(player);
            var family = new AuthSession(player, PrincipalType.ACCOUNT, NOW, NOW.plusSeconds(300000));
            entities.persist(family);
            return new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.PLAYER);
        });
    }

    @BeforeEach void fixtures() {
        principal = actor();
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F32_5_CONCURRENT')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F32_5_CONCURRENT'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F32_5_CONCURRENT_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = version(question, 1, number, "B");
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "fifty_concurrent_" + number));
        }
    }

    private UUID version(long question, int revision, int number, String correct) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth',?,'Hidden explanation',?,?,?)
                """, id, question, revision, number, category, subcategory, correct,
                "fifty_concurrent_" + number, "a".repeat(64), NOW.atOffset(ZoneOffset.UTC));
        return id;
    }

    @AfterEach void removeOwnedFixtures() {
        if (gameId != null) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
            jdbc.update("DELETE FROM game_fifty_fifty_uses WHERE session_id=?", gameId);
            jdbc.update("DELETE FROM game_answers WHERE session_id=?", gameId);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id=?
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

    private void game(boolean timed) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = new GameSession(entities.getReference(Player.class, principal.playerId()),
                    entities.getReference(GameRuleSet.class, rule), timed, new UUID(0, 1), selected, NOW);
            gameId = game.getId(); games.insert(game);
            game.present(1, NOW, NOW.plusSeconds(10));
            game.startAnswering(NOW, timed ? NOW.plusSeconds(30) : null);
            games.flush();
        });
    }

    private static final UUID HELP = new UUID(0, 2);
    private static final UUID SECOND = new UUID(0, 3);
    private static final UUID ANSWER = new UUID(0, 4);
    private final AtomicInteger draws = new AtomicInteger();

    private Clock clock(long seconds) { return Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC); }

    private FiftyFiftyService helpService(Clock clock, int retainedWrong) {
        var random = new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected random operation"); }
            @Override public int nextInt(int bound) {
                assertThat(bound).isEqualTo(3);
                draws.incrementAndGet();
                return retainedWrong;
            }
        };
        return new FiftyFiftyService(identities, families, credentials, games, commands, uses, audiences,
                new FiftyFiftySelectionService(random), mapper, reconciliation, clock);
    }

    private FiftyFiftyResponse help(long seconds, UUID requestId, int retainedWrong) {
        return new TransactionTemplate(transactions).execute(tx ->
                helpService(clock(seconds), retainedWrong).use(principal, gameId, requestId, 1));
    }

    private GameAnswerResponse answer(long seconds, UUID requestId, String option) {
        return new TransactionTemplate(transactions).execute(tx -> new GameAnswerService(identities, families,
                credentials, games, commands, answers, uses, audiences, scoring, answerMapper, reconciliation, clock(seconds))
                .submit(principal, gameId, requestId, 1, option));
    }

    private GamePresentationResponse current(long seconds) {
        return new TransactionTemplate(transactions).execute(tx -> new GamePresentationService(identities,
                families, credentials, games, commands, uses, audienceService, phoneService, expertService, presentationMapper, reconciliation, clock(seconds))
                .current(principal, gameId));
    }

    /** First result is flushed but uncommitted; second preloads stale root then demonstrably waits before release. */
    private List<Object> overlap(Supplier<?> firstAction, Supplier<?> secondAction, boolean rollbackFirst,
            Runnable whileWaiting) throws Exception {
        var flushed = new CountDownLatch(1);
        var preloaded = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                var result = firstAction.get(); games.flush(); flushed.countDown();
                try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
                if (rollbackFirst) tx.setRollbackOnly();
                return result;
            }));
            assertThat(flushed.await(5, TimeUnit.SECONDS)).isTrue();
            var second = executor.submit(() -> {
                try {
                    return new TransactionTemplate(transactions).execute(tx -> {
                        var stale = games.findByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
                        assertThat(stale.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
                        preloaded.countDown();
                        return secondAction.get();
                    });
                } catch (AppException error) { return error.getErrorCode(); }
            });
            assertThat(preloaded.await(2, TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            whileWaiting.run(); release.countDown();
            return List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private List<Object> overlap(Supplier<?> first, Supplier<?> second, boolean rollbackFirst) throws Exception {
        return overlap(first, second, rollbackFirst, () -> {});
    }

    private Map<String, Object> root() { return jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", gameId); }

    private void counts(int helpCount, int answerCount, int commandCount) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_fifty_fifty_uses WHERE session_id=?", Integer.class, gameId)).isEqualTo(helpCount);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, gameId)).isEqualTo(answerCount);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, gameId)).isEqualTo(commandCount);
    }

    private void sameWindow(Map<String, Object> before) {
        var after = root();
        for (String field : List.of("RULE_SET_ID", "TIMER_ENABLED", "CURRENT_QUESTION_NUMBER", "PRESENTED_AT",
                "PRESENTATION_EXPIRES_AT", "ANSWER_STARTED_AT", "EXPIRES_AT", "CREATED_AT", "CREATE_REQUEST_ID")) {
            assertThat(after.get(field)).as(field).isEqualTo(before.get(field));
        }
    }

    private void preserved(Map<String, List<Map<String, Object>>> before, String... changedTables) {
        var after = snapshot(); var changed = Set.of(changedTables);
        before.forEach((table, rows) -> {
            if (!changed.contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
    }

    private void saved(FiftyFiftyResponse result, UUID requestId) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var use = uses.findBySessionIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(mapper.toResponse(use)).isEqualTo(result);
            assertThat(use.getId().version()).isEqualTo(7);
            assertThat(use.getId().getMostSignificantBits() >>> 16).isEqualTo(result.usedAt().toEpochMilli());
            var receipt = commands.findBySessionIdAndRequestId(gameId, requestId).orElseThrow();
            assertThat(receipt.getFiftyFiftyId()).isEqualTo(use.getId());
            assertThat(receipt.getRecordedAt()).isEqualTo(use.getUsedAt());
            assertThat(receipt.getTimerEnabled()).isEqualTo(result.timerEnabled());
        });
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void competingHelpReplaysSameRequestOrRejectsDifferentRequestWithoutReroll(boolean timed, boolean sameRequest) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> help(5, HELP, 0), () -> help(6, sameRequest ? HELP : SECOND, 2), false);
        var winner = (FiftyFiftyResponse) outcomes.getFirst();
        assertThat(winner.eliminatedOptions()).containsExactly("C", "D");
        assertThat(outcomes.get(1)).isEqualTo(sameRequest ? winner : ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(root()).isEqualTo(original); counts(1, 0, 1); saved(winner, HELP);
        assertThat(draws.get()).isEqualTo(1);
        assertThat(current(6).fiftyFifty().eliminatedOptions()).isEqualTo(winner.eliminatedOptions());
        assertThat(current(6).fiftyFifty().used()).isTrue();
        var after = snapshot();
        assertThat(help(100, HELP, 2)).isEqualTo(winner);
        assertThat(snapshot()).isEqualTo(after); assertThat(draws.get()).isEqualTo(1);
        preserved(before, "GAME_FIFTY_FIFTY_USES", "GAME_PRESENTATION_COMMANDS");
        // Lazy lifecycle processing preserves an accepted outcome and the original answer window.
        var later = current(timed ? 30 : 172800);
        assertThat(later.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(later.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(later.fiftyFifty().eliminatedOptions()).isEqualTo(winner.eliminatedOptions());
        assertThat(help(172801, HELP, 2)).isEqualTo(winner);
        saved(winner, HELP); counts(1, timed ? 1 : 0, 1);
    }

    @ParameterizedTest @CsvSource({"HELP_FIRST_REMOVED,true", "HELP_FIRST_REMOVED,false",
            "HELP_FIRST_RETAINED,true", "HELP_FIRST_RETAINED,false", "ANSWER_FIRST_CORRECT,true", "ANSWER_FIRST_CORRECT,false",
            "ANSWER_FIRST_WRONG,true", "ANSWER_FIRST_WRONG,false"})
    void answerAndHelpRespectObservedCommitOrderAndOnlyLegitimateAnswerHistory(String scenario, boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        boolean helpFirst = scenario.startsWith("HELP");
        boolean removed = scenario.equals("HELP_FIRST_REMOVED");
        boolean wrong = scenario.equals("ANSWER_FIRST_WRONG");
        String option = removed || wrong ? "C" : "B";
        Supplier<?> help = () -> help(helpFirst ? 5 : 6, HELP, 0);
        Supplier<?> submit = () -> answer(helpFirst ? 6 : 5, ANSWER, option);
        var outcomes = overlap(helpFirst ? help : submit, helpFirst ? submit : help, false);
        if (helpFirst) {
            var acceptedHelp = (FiftyFiftyResponse) outcomes.getFirst(); saved(acceptedHelp, HELP);
            assertThat(acceptedHelp.eliminatedOptions()).containsExactly("C", "D");
            if (removed) assertThat(outcomes.get(1)).isEqualTo(ErrorCode.GAME_OPTION_ELIMINATED);
            else assertThat(((GameAnswerResponse) outcomes.get(1)).outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
            counts(1, removed ? 0 : 1, removed ? 1 : 2);
        } else {
            var accepted = (GameAnswerResponse) outcomes.getFirst();
            assertThat(accepted.outcome()).isEqualTo(wrong ? GameAnswerOutcome.WRONG : GameAnswerOutcome.CORRECT);
            assertThat(outcomes.get(1)).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
            assertThat(answer(100, ANSWER, option)).isEqualTo(accepted);
            counts(0, 1, 1);
        }
        var state = root();
        assertThat(state.get("PHASE")).isEqualTo(removed ? "QUESTION_ACTIVE" : wrong ? "FINISHED" : "BETWEEN_QUESTIONS");
        assertThat(state.get("SCORE")).isEqualTo(removed || wrong ? 0L : 100L);
        assertThat(state.get("GUARANTEED_SCORE")).isEqualTo(removed || wrong ? 0L : 100L);
        assertThat(state.get("ACTIVE_PLAYER_ID")).isEqualTo(wrong ? null : principal.playerId());
        sameWindow(original);
        var metadata = current(6).fiftyFifty();
        assertThat(metadata.used()).isEqualTo(helpFirst);
        assertThat(metadata.eliminatedOptions()).isEqualTo(helpFirst ? List.of("C", "D") : List.of());
        assertThat(draws.get()).isEqualTo(helpFirst ? 1 : 0);
        preserved(before, "GAME_SESSIONS", "GAME_FIFTY_FIFTY_USES", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void sharedRequestBetweenHelpAndAnswerConflictsByActionAfterEitherWinner(boolean timed, boolean helpFirst) throws Exception {
        game(timed); var original = root();
        var outcomes = overlap(helpFirst ? () -> help(5, HELP, 0) : () -> answer(5, HELP, "B"),
                helpFirst ? () -> answer(6, HELP, "B") : () -> help(6, HELP, 2), false);
        assertThat(outcomes.get(1)).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(root().get("PHASE")).isEqualTo(helpFirst ? "QUESTION_ACTIVE" : "BETWEEN_QUESTIONS");
        counts(helpFirst ? 1 : 0, helpFirst ? 0 : 1, 1); sameWindow(original);
        var beforeReplay = snapshot();
        Object replay = helpFirst ? help(100, HELP, 2) : answer(100, HELP, "B");
        assertThat(replay).isEqualTo(outcomes.getFirst());
        assertThat(snapshot()).isEqualTo(beforeReplay);
        assertThat(draws.get()).isEqualTo(helpFirst ? 1 : 0);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackHelpCannotConsumeLifelineOrLeakItsLabelsToWaitingHelp(boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> help(5, HELP, 0), () -> help(6, SECOND, 2), true);
        var discarded = (FiftyFiftyResponse) outcomes.getFirst();
        var committed = (FiftyFiftyResponse) outcomes.get(1);
        assertThat(discarded.eliminatedOptions()).containsExactly("C", "D");
        assertThat(committed.eliminatedOptions()).containsExactly("A", "C");
        assertThat(committed.usedAt()).isEqualTo(NOW.plusSeconds(6));
        saved(committed, SECOND); counts(1, 0, 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND request_id=?",
                Integer.class, gameId, HELP)).isZero();
        assertThat(root()).isEqualTo(original);
        assertThat(current(6).fiftyFifty().eliminatedOptions()).isEqualTo(committed.eliminatedOptions());
        assertThat(help(100, SECOND, 0)).isEqualTo(committed);
        assertThat(draws.get()).isEqualTo(2);
        preserved(before, "GAME_FIFTY_FIFTY_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackHelpDoesNotRejectWaitingAnswerToDiscardedEliminatedLabel(boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> help(5, HELP, 0), () -> answer(6, ANSWER, "C"), true);
        assertThat(((FiftyFiftyResponse) outcomes.getFirst()).eliminatedOptions()).contains("C");
        var committed = (GameAnswerResponse) outcomes.get(1);
        assertThat(committed.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
        assertThat(committed.score()).isZero();
        assertThat(root().get("PHASE")).isEqualTo("FINISHED");
        assertThat(root().get("ACTIVE_PLAYER_ID")).isNull();
        assertThat(current(6).fiftyFifty().used()).isFalse();
        assertThat(current(6).fiftyFifty().eliminatedOptions()).isEmpty();
        counts(0, 1, 1); sameWindow(original);
        assertThat(answer(100, ANSWER, "C")).isEqualTo(committed);
        assertThat(draws.get()).isEqualTo(1);
        preserved(before, "GAME_SESSIONS", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void useSamplesClockAfterSessionWaitForExactTimedExpiryOrLongUntimedAcceptance(boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var now = new AtomicReference<>(NOW.plusSeconds(5));
        var advancing = mock(Clock.class); when(advancing.instant()).thenAnswer(ignored -> now.get());
        long afterWait = timed ? 30 : 172800;
        var outcomes = overlap(() -> {
            games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            return "LOCK_HELD";
        }, () -> helpService(advancing, 0).use(principal, gameId, HELP, 1), false,
                () -> now.set(NOW.plusSeconds(afterWait)));
        if (timed) {
            assertThat(outcomes.get(1)).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED);
            assertThat(snapshot()).isEqualTo(before); counts(0, 0, 0);
            assertThat(draws.get()).isZero();
        } else {
            var committed = (FiftyFiftyResponse) outcomes.get(1);
            assertThat(committed.usedAt()).isEqualTo(NOW.plusSeconds(afterWait));
            assertThat(committed.timerEnabled()).isFalse(); saved(committed, HELP);
            assertThat(root()).isEqualTo(original); counts(1, 0, 1);
            assertThat(draws.get()).isEqualTo(1);
        }
        var reloaded = current(afterWait);
        assertThat(reloaded.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(reloaded.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(reloaded.fiftyFifty().used()).isEqualTo(!timed);
        sameWindow(original);
    }

    @Test void familyRevocationCommittedWhileHelpWaitsDeniesBeforeDrawingOrRecording() throws Exception {
        game(false); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> {
            identities.lock(principal);
            credentials.lockCurrentFamily(principal.authSessionId(), principal.playerId()).orElseThrow().revoke(NOW.plusSeconds(5));
            return "REVOKED";
        }, () -> help(6, HELP, 0), false);
        assertThat(outcomes.get(1)).isEqualTo(ErrorCode.UNAUTHENTICATED);
        assertThat(root()).isEqualTo(original); counts(0, 0, 0); assertThat(draws.get()).isZero();
        preserved(before, "AUTH_SESSIONS");
        var committed = snapshot();
        assertThat(catchThrowableOfType(AppException.class, () -> current(6)).getErrorCode()).isEqualTo(ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(committed);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void trustedLifecycleEntryPreservesAcceptedHelpAndSavedWindowOnTimeoutOrUntimedNoop(boolean timed) {
        game(timed);
        var accepted = help(5, HELP, 0);
        var outcome = jdbc.queryForList("SELECT * FROM game_fifty_fifty_uses WHERE session_id=?", gameId);
        var receipts = jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId);
        long seconds = timed ? 30 : 172800;
        var candidates = new TransactionTemplate(transactions).execute(tx ->
                games.findDueLifecycleCandidates(NOW.plusSeconds(seconds), 10));
        assertThat(candidates).hasSize(timed ? 1 : 0);
        if (timed) assertThat(candidates.getFirst().sessionId()).isEqualTo(gameId);
        var background = new GameReconciliationService(players, games, answers, new GameTimingService(), scoring, clock(seconds));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> background.reconcile(principal.playerId(), gameId));
        var settled = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> background.reconcile(principal.playerId(), gameId));
        var reloaded = current(seconds);
        assertThat(reloaded.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(reloaded.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(reloaded.fiftyFifty().used()).isTrue();
        assertThat(reloaded.fiftyFifty().eliminatedOptions()).isEqualTo(accepted.eliminatedOptions());
        assertThat(help(seconds + 1, HELP, 2)).isEqualTo(accepted);
        assertThat(snapshot()).isEqualTo(settled);
        assertThat(jdbc.queryForList("SELECT * FROM game_fifty_fifty_uses WHERE session_id=?", gameId)).isEqualTo(outcome);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId)).isEqualTo(receipts);
        counts(1, timed ? 1 : 0, 1); assertThat(draws.get()).isEqualTo(1);
    }
}
