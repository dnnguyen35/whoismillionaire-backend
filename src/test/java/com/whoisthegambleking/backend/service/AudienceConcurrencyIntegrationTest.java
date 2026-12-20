package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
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
import com.whoisthegambleking.backend.mapper.AudienceMapper;
import com.whoisthegambleking.backend.mapper.FiftyFiftyMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Bounded observed H2 lock waits with committed state/rollback evidence; no PostgreSQL inference. */
class AudienceConcurrencyIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PhoneFriendService phoneService;
    @Autowired private ExpertPanelService expertService;
    @Autowired private AudienceService audienceService;
    @Autowired private FiftyFiftyMapper fiftyMapper;
    @Autowired private AudienceMapper mapper;
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository uses;
    @Autowired private LoginIdentityRepository players;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameFiftyFiftyUseRepository fifties;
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
            var player = new Player("Audience member", AvatarCode.AVATAR_01, NOW);
            var account = new Account("audience-concurrency@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F33_6_CONCURRENT')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F33_6_CONCURRENT'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F33_6_CONCURRENT_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = version(question, 1, number, "B");
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "audience_concurrent_" + number));
        }
    }

    private UUID version(long question, int revision, int number, String correct) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth',?,'Hidden explanation',?,?,?)
                """, id, question, revision, number, category, subcategory, correct,
                "audience_concurrent_" + number, "a".repeat(64), NOW.atOffset(ZoneOffset.UTC));
        return id;
    }

    @AfterEach void removeOwnedFixtures() {
        if (gameId != null) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
            jdbc.update("DELETE FROM game_audience_uses WHERE session_id=?", gameId);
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
    private final AtomicInteger polls = new AtomicInteger();
    private final AtomicInteger fiftyDraws = new AtomicInteger();

    private Clock clock(long seconds) { return Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC); }

    private AudienceService audienceService(Clock clock, int correctShare) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected random operation"); }
            @Override public int nextInt(int origin, int bound) {
                if (bound == 101) {
                    polls.incrementAndGet();
                    return Math.max(origin, correctShare);
                }
                return origin;
            }
        };
        return new AudienceService(identities, families, credentials, games, commands, uses, fifties,
                new AudienceDistributionService(random), new AudienceProjectionService(), mapper, reconciliation, clock);
    }

    private AudienceResponse audience(long seconds, UUID requestId, int correctShare) {
        return new TransactionTemplate(transactions).execute(tx ->
                audienceService(clock(seconds), correctShare).use(principal, gameId, requestId, 1));
    }

    private FiftyFiftyResponse fifty(long seconds, UUID requestId) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected random operation"); }
            @Override public int nextInt(int bound) {
                assertThat(bound).isEqualTo(3); fiftyDraws.incrementAndGet(); return 1;
            }
        };
        return new TransactionTemplate(transactions).execute(tx -> new FiftyFiftyService(identities,
                families, credentials, games, commands, fifties, uses, new FiftyFiftySelectionService(random),
                fiftyMapper, reconciliation, clock(seconds)).use(principal, gameId, requestId, 1));
    }

    private GameAnswerResponse answer(long seconds, UUID requestId, String option) {
        return new TransactionTemplate(transactions).execute(tx -> new GameAnswerService(identities, families,
                credentials, games, commands, answers, fifties, uses, scoring, answerMapper, reconciliation, clock(seconds))
                .submit(principal, gameId, requestId, 1, option));
    }

    private GamePresentationResponse current(long seconds) {
        return new TransactionTemplate(transactions).execute(tx -> new GamePresentationService(identities,
                families, credentials, games, commands, fifties, audienceService, phoneService, expertService, presentationMapper, reconciliation, clock(seconds))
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

    private void counts(int audienceCount, int fiftyCount, int answerCount, int commandCount) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_audience_uses WHERE session_id=?", Integer.class, gameId)).isEqualTo(audienceCount);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_fifty_fifty_uses WHERE session_id=?", Integer.class, gameId)).isEqualTo(fiftyCount);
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

    private void saved(AudienceResponse result, UUID requestId) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var use = uses.findBySessionIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(mapper.toResponse(use)).isEqualTo(result);
            assertThat(use.getId().version()).isEqualTo(7);
            assertThat(use.getId().getMostSignificantBits() >>> 16).isEqualTo(result.usedAt().toEpochMilli());
            var receipt = commands.findBySessionIdAndRequestId(gameId, requestId).orElseThrow();
            assertThat(receipt.getAudienceId()).isEqualTo(use.getId());
            assertThat(receipt.getRecordedAt()).isEqualTo(use.getUsedAt());
            assertThat(receipt.getTimerEnabled()).isEqualTo(result.timerEnabled());
        });
    }

    private static Map<String, Integer> originalPoll() { return Map.of("A", 24, "B", 26, "C", 25, "D", 25); }
    private static Map<String, Integer> reducedPoll() { return Map.of("A", 0, "B", 51, "C", 49, "D", 0); }

    private void assertNoReceipt(UUID requestId) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND request_id=?",
                Integer.class, gameId, requestId)).isZero();
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void competingAudienceUsesReplaySameRequestOrRejectNewRequestWithoutAnotherPoll(boolean timed, boolean sameRequest) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> audience(5, HELP, 26), () -> audience(6, sameRequest ? HELP : SECOND, 60), false);
        var winner = (AudienceResponse) outcomes.getFirst();
        assertThat(winner.percentages()).isEqualTo(originalPoll());
        assertThat(outcomes.get(1)).isEqualTo(sameRequest ? winner : ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(root()).isEqualTo(original); counts(1, 0, 0, 1); saved(winner, HELP);
        assertThat(polls.get()).isEqualTo(1);
        assertThat(current(6).audience().percentages()).isEqualTo(winner.percentages());
        assertThat(current(6).audience().used()).isTrue();
        var after = snapshot();
        assertThat(audience(100, HELP, 60)).isEqualTo(winner);
        assertThat(snapshot()).isEqualTo(after); assertThat(polls.get()).isEqualTo(1);
        preserved(before, "GAME_AUDIENCE_USES", "GAME_PRESENTATION_COMMANDS");
        var later = current(timed ? 30 : 172800);
        assertThat(later.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(later.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(later.audience().percentages()).isEqualTo(winner.percentages());
        assertThat(audience(172801, HELP, 60)).isEqualTo(winner);
        saved(winner, HELP); counts(1, 0, timed ? 1 : 0, 1);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackAudienceCannotConsumeHelpOrLeakItsPollToWaitingUse(boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> audience(5, HELP, 26), () -> audience(6, SECOND, 60), true);
        var discarded = (AudienceResponse) outcomes.getFirst();
        var committed = (AudienceResponse) outcomes.get(1);
        assertThat(discarded.percentages()).isEqualTo(originalPoll());
        assertThat(committed.percentages()).isEqualTo(Map.of("A", 0, "B", 60, "C", 0, "D", 40));
        assertThat(committed.usedAt()).isEqualTo(NOW.plusSeconds(6));
        saved(committed, SECOND); counts(1, 0, 0, 1); assertNoReceipt(HELP);
        assertThat(root()).isEqualTo(original);
        assertThat(current(6).audience().percentages()).isEqualTo(committed.percentages());
        assertThat(audience(100, SECOND, 26)).isEqualTo(committed);
        assertThat(polls.get()).isEqualTo(2);
        preserved(before, "GAME_AUDIENCE_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @CsvSource({"AUDIENCE_FIRST_WRONG,true", "AUDIENCE_FIRST_WRONG,false",
            "ANSWER_FIRST_CORRECT,true", "ANSWER_FIRST_CORRECT,false", "ANSWER_FIRST_WRONG,true", "ANSWER_FIRST_WRONG,false"})
    void audienceAndAnswerFollowObservedCommitOrderAndKeepLegitimateAnswerHistory(String scenario, boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        boolean audienceFirst = scenario.startsWith("AUDIENCE");
        boolean correct = scenario.endsWith("CORRECT");
        String option = correct ? "B" : "C";
        Supplier<?> help = () -> audience(audienceFirst ? 5 : 6, HELP, 26);
        Supplier<?> submit = () -> answer(audienceFirst ? 6 : 5, ANSWER, option);
        var outcomes = overlap(audienceFirst ? help : submit, audienceFirst ? submit : help, false);
        var acceptedAnswer = (GameAnswerResponse) outcomes.get(audienceFirst ? 1 : 0);
        assertThat(acceptedAnswer.outcome()).isEqualTo(correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG);
        if (audienceFirst) {
            var acceptedAudience = (AudienceResponse) outcomes.getFirst(); saved(acceptedAudience, HELP);
            assertThat(acceptedAudience.percentages()).isEqualTo(originalPoll());
            assertThat(audience(100, HELP, 60)).isEqualTo(acceptedAudience);
        } else assertThat(outcomes.get(1)).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(answer(100, ANSWER, option)).isEqualTo(acceptedAnswer);
        counts(audienceFirst ? 1 : 0, 0, 1, audienceFirst ? 2 : 1); sameWindow(original);
        assertThat(root().get("PHASE")).isEqualTo(correct ? "BETWEEN_QUESTIONS" : "FINISHED");
        assertThat(root().get("SCORE")).isEqualTo(correct ? 100L : 0L);
        assertThat(root().get("GUARANTEED_SCORE")).isEqualTo(correct ? 100L : 0L);
        assertThat(root().get("ACTIVE_PLAYER_ID")).isEqualTo(correct ? principal.playerId() : null);
        var metadata = current(6).audience();
        assertThat(metadata.used()).isEqualTo(audienceFirst);
        assertThat(metadata.percentages()).isEqualTo(audienceFirst ? originalPoll() : Map.of());
        assertThat(polls.get()).isEqualTo(audienceFirst ? 1 : 0);
        preserved(before, "GAME_SESSIONS", "GAME_AUDIENCE_USES", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @CsvSource({"answer,true", "answer,false", "fifty,true", "fifty,false"})
    void sharedRequestConflictsByActionAfterEitherCommittedWinner(String otherAction, boolean audienceFirst) throws Exception {
        game(false); var before = snapshot(); var original = root();
        Supplier<?> firstOther = otherAction.equals("answer") ? () -> answer(5, HELP, "B") : () -> fifty(5, HELP);
        Supplier<?> secondOther = otherAction.equals("answer") ? () -> answer(6, HELP, "B") : () -> fifty(6, HELP);
        var outcomes = overlap(audienceFirst ? () -> audience(5, HELP, 26) : firstOther,
                audienceFirst ? secondOther : () -> audience(6, HELP, 60), false);
        assertThat(outcomes.get(1)).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        boolean answerWon = !audienceFirst && otherAction.equals("answer");
        counts(audienceFirst ? 1 : 0, !audienceFirst && !answerWon ? 1 : 0, answerWon ? 1 : 0, 1);
        assertThat(root().get("PHASE")).isEqualTo(answerWon ? "BETWEEN_QUESTIONS" : "QUESTION_ACTIVE");
        sameWindow(original);
        var after = snapshot();
        Object replay = audienceFirst ? audience(100, HELP, 60)
                : otherAction.equals("answer") ? answer(100, HELP, "B") : fifty(100, HELP);
        assertThat(replay).isEqualTo(outcomes.getFirst()); assertThat(snapshot()).isEqualTo(after);
        assertThat(polls.get()).isEqualTo(audienceFirst ? 1 : 0);
        assertThat(fiftyDraws.get()).isEqualTo(!audienceFirst && !answerWon ? 1 : 0);
        preserved(before, "GAME_SESSIONS", "GAME_AUDIENCE_USES", "GAME_FIFTY_FIFTY_USES", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackAudienceOrAnswerCannotConsumeOrCloseTheWaitingCommand(boolean audienceFirst) throws Exception {
        game(false); var before = snapshot(); var original = root();
        var outcomes = overlap(audienceFirst ? () -> audience(5, HELP, 26) : () -> answer(5, ANSWER, "C"),
                audienceFirst ? () -> answer(6, ANSWER, "C") : () -> audience(6, HELP, 60), true);
        if (audienceFirst) {
            var committed = (GameAnswerResponse) outcomes.get(1);
            assertThat(committed.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
            assertThat(committed.score()).isZero();
            assertThat(answer(100, ANSWER, "C")).isEqualTo(committed);
            assertThat(root().get("PHASE")).isEqualTo("FINISHED");
            assertThat(current(6).audience().used()).isFalse();
            counts(0, 0, 1, 1); assertNoReceipt(HELP);
        } else {
            var committed = (AudienceResponse) outcomes.get(1); saved(committed, HELP);
            assertThat(committed.percentages().get("B")).isEqualTo(60);
            assertThat(root()).isEqualTo(original);
            assertThat(current(6).audience().percentages()).isEqualTo(committed.percentages());
            counts(1, 0, 0, 1); assertNoReceipt(ANSWER);
        }
        sameWindow(original); assertThat(polls.get()).isEqualTo(1);
        preserved(before, "GAME_SESSIONS", "GAME_AUDIENCE_USES", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void eitherAudienceAndFiftyOrderCommitsOneOriginalPollAndProjectsOnlyCurrent(boolean timed, boolean audienceFirst) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var outcomes = overlap(audienceFirst ? () -> audience(5, HELP, 26) : () -> fifty(5, SECOND),
                audienceFirst ? () -> fifty(6, SECOND) : () -> audience(6, HELP, 26), false);
        var acceptedAudience = (AudienceResponse) outcomes.get(audienceFirst ? 0 : 1);
        var acceptedFifty = (FiftyFiftyResponse) outcomes.get(audienceFirst ? 1 : 0);
        assertThat(acceptedAudience.percentages()).isEqualTo(audienceFirst ? originalPoll() : reducedPoll());
        assertThat(acceptedAudience.eliminatedOptions()).isEqualTo(audienceFirst ? List.of() : List.of("A", "D"));
        assertThat(acceptedFifty.eliminatedOptions()).containsExactly("A", "D");
        saved(acceptedAudience, HELP); counts(1, 1, 0, 2);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var poll = uses.findBySessionIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            var fifty = fifties.findBySessionIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(poll.getFiftyFiftyId()).isEqualTo(audienceFirst ? null : fifty.getId());
            assertThat(fiftyMapper.toResponse(fifty)).isEqualTo(acceptedFifty);
            assertThat(commands.findBySessionIdAndRequestId(gameId, SECOND).orElseThrow().getFiftyFiftyId()).isEqualTo(fifty.getId());
        });
        assertThat(current(6).audience().percentages()).isEqualTo(reducedPoll());
        assertThat(current(6).fiftyFifty().eliminatedOptions()).containsExactly("A", "D");
        assertThat(root()).isEqualTo(original);
        var committed = snapshot();
        assertThat(audience(100, HELP, 60)).isEqualTo(acceptedAudience);
        assertThat(fifty(100, SECOND)).isEqualTo(acceptedFifty);
        assertThat(snapshot()).isEqualTo(committed);
        assertThat(polls.get()).isEqualTo(1); assertThat(fiftyDraws.get()).isEqualTo(1);
        preserved(before, "GAME_AUDIENCE_USES", "GAME_FIFTY_FIFTY_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackCrossHelpCannotLeakExclusionsOrReserveSharedRequest(boolean audienceFirst) throws Exception {
        game(false); var before = snapshot(); var original = root();
        // Same request ID belongs only to the committed action after the first transaction rolls back.
        var outcomes = overlap(audienceFirst ? () -> audience(5, HELP, 26) : () -> fifty(5, HELP),
                audienceFirst ? () -> fifty(6, HELP) : () -> audience(6, HELP, 26), true);
        if (audienceFirst) {
            assertThat(((FiftyFiftyResponse) outcomes.get(1)).eliminatedOptions()).containsExactly("A", "D");
            assertThat(current(6).audience().used()).isFalse();
            counts(0, 1, 0, 1);
        } else {
            var committed = (AudienceResponse) outcomes.get(1); saved(committed, HELP);
            assertThat(committed.percentages()).isEqualTo(originalPoll());
            assertThat(committed.eliminatedOptions()).isEmpty();
            assertThat(current(6).audience().percentages()).isEqualTo(originalPoll());
            assertThat(current(6).fiftyFifty().used()).isFalse();
            counts(1, 0, 0, 1);
        }
        assertThat(root()).isEqualTo(original); assertThat(polls.get()).isEqualTo(1); assertThat(fiftyDraws.get()).isEqualTo(1);
        preserved(before, "GAME_AUDIENCE_USES", "GAME_FIFTY_FIFTY_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void useSamplesClockAfterSessionWaitForExactExpiryOrLongUntimedAcceptance(boolean timed) throws Exception {
        game(timed); var before = snapshot(); var original = root();
        var now = new AtomicReference<>(NOW.plusSeconds(5));
        var advancing = mock(Clock.class); when(advancing.instant()).thenAnswer(ignored -> now.get());
        long afterWait = timed ? 30 : 172800;
        var outcomes = overlap(() -> {
            games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow(); return "LOCK_HELD";
        }, () -> audienceService(advancing, 26).use(principal, gameId, HELP, 1), false,
                () -> now.set(NOW.plusSeconds(afterWait)));
        if (timed) {
            assertThat(outcomes.get(1)).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED);
            assertThat(snapshot()).isEqualTo(before); counts(0, 0, 0, 0); assertThat(polls.get()).isZero();
        } else {
            var committed = (AudienceResponse) outcomes.get(1);
            assertThat(committed.usedAt()).isEqualTo(NOW.plusSeconds(afterWait));
            assertThat(committed.percentages()).isEqualTo(originalPoll());
            assertThat(committed.timerEnabled()).isFalse(); saved(committed, HELP);
            assertThat(root()).isEqualTo(original); counts(1, 0, 0, 1); assertThat(polls.get()).isEqualTo(1);
        }
        var reloaded = current(afterWait);
        assertThat(reloaded.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(reloaded.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(reloaded.audience().used()).isEqualTo(!timed); sameWindow(original);
    }

    @Test void familyRevocationCommittedWhileAudienceWaitsDeniesBeforeDrawingOrRecording() throws Exception {
        game(false); var before = snapshot(); var original = root();
        var outcomes = overlap(() -> {
            identities.lock(principal);
            credentials.lockCurrentFamily(principal.authSessionId(), principal.playerId()).orElseThrow().revoke(NOW.plusSeconds(5));
            return "REVOKED";
        }, () -> audience(6, HELP, 26), false);
        assertThat(outcomes.get(1)).isEqualTo(ErrorCode.UNAUTHENTICATED);
        assertThat(root()).isEqualTo(original); counts(0, 0, 0, 0); assertThat(polls.get()).isZero();
        preserved(before, "AUTH_SESSIONS");
        var committed = snapshot();
        assertThat(catchThrowableOfType(AppException.class, () -> current(6)).getErrorCode()).isEqualTo(ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(committed);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void trustedLifecycleAndReloadPreserveBothOriginalHelpsAndCurrentProjection(boolean timed) {
        game(timed);
        var acceptedAudience = audience(5, HELP, 26); var acceptedFifty = fifty(6, SECOND);
        var pollRows = jdbc.queryForList("SELECT * FROM game_audience_uses WHERE session_id=?", gameId);
        var fiftyRows = jdbc.queryForList("SELECT * FROM game_fifty_fifty_uses WHERE session_id=?", gameId);
        var receipts = jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId);
        long seconds = timed ? 30 : 172800;
        var candidates = new TransactionTemplate(transactions).execute(tx -> games.findDueLifecycleCandidates(NOW.plusSeconds(seconds), 10));
        assertThat(candidates).hasSize(timed ? 1 : 0);
        if (timed) assertThat(candidates.getFirst().sessionId()).isEqualTo(gameId);
        var background = new GameReconciliationService(players, games, answers, new GameTimingService(), scoring, clock(seconds));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> background.reconcile(principal.playerId(), gameId));
        var settled = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> background.reconcile(principal.playerId(), gameId));
        var reloaded = current(seconds);
        assertThat(reloaded.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(reloaded.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        assertThat(reloaded.audience().used()).isTrue();
        assertThat(reloaded.audience().percentages()).isEqualTo(reducedPoll());
        assertThat(reloaded.fiftyFifty().eliminatedOptions()).isEqualTo(acceptedFifty.eliminatedOptions());
        assertThat(audience(seconds + 1, HELP, 60)).isEqualTo(acceptedAudience);
        assertThat(fifty(seconds + 1, SECOND)).isEqualTo(acceptedFifty);
        assertThat(snapshot()).isEqualTo(settled);
        assertThat(jdbc.queryForList("SELECT * FROM game_audience_uses WHERE session_id=?", gameId)).isEqualTo(pollRows);
        assertThat(jdbc.queryForList("SELECT * FROM game_fifty_fifty_uses WHERE session_id=?", gameId)).isEqualTo(fiftyRows);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId)).isEqualTo(receipts);
        counts(1, 1, timed ? 1 : 0, 2); assertThat(polls.get()).isEqualTo(1); assertThat(fiftyDraws.get()).isEqualTo(1);
    }
}
