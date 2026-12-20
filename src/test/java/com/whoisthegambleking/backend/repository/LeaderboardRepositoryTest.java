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
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.projection.LeaderboardEntrySnapshot;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.time.Clock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.junit.jupiter.params.provider.ValueSource;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.service.GameScoringService;
import com.whoisthegambleking.backend.service.LeaderboardCriteriaService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** Real one-statement ranking/page/count SQL; viewer authorization and HTTP remain F38.4/F38.5. */
class LeaderboardRepositoryTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(32 * 86400L);
    @Autowired private GameSessionRepository games;
    @Autowired private LeaderboardRepository boards;
    private UUID owner;
    private UUID other;
    private UUID rule;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final List<UUID> sessions = new ArrayList<>();

    @BeforeEach void fixtures() {
        owner = actor("PLAYER"); other = actor("PLAYER");
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                    10, 120, true, true, true), BASE);
            entities.persist(rules); rule = rules.getId();
        });
        jdbc.update("INSERT INTO categories(code) VALUES ('F38_3_BOARD')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F38_3_BOARD'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F38_3_BOARD_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(BASE), time(BASE));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(BASE);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Hidden question','A','B','C','D','B','Hidden explanation',?,?,?)
                    """, version, question, number, category, subcategory, "board_" + number, "a".repeat(64), time(BASE));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "board_" + number));
        }

    }

    private OffsetDateTime time(Instant instant) { return instant.atOffset(ZoneOffset.UTC); }

    private UUID actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Board " + role, AvatarCode.AVATAR_01, BASE);
            if (!role.equals("GUEST")) {
                var account = new Account(UuidCreator.getTimeOrderedEpoch(BASE) + "@board.test", "fixture-hash",
                        AccountRole.valueOf(role), BASE);
                entities.persist(account); player.linkAccount(account, BASE);
            }
            entities.persist(player); return player.getId();
        });
    }

    private GameSession create(UUID player, UUID ruleId, boolean timed, Instant at) {
        var saved = entities.getReference(GameRuleSet.class, ruleId);
        var game = new GameSession(entities.getReference(Player.class, player), saved, timed,
                new UUID(0, sessions.size() + 1), selected.subList(0, saved.getQuestionCount()), at);
        sessions.add(game.getId()); games.insert(game); games.flush(); return game;
    }

    private void activate(GameSession game, int number, Instant at) {
        game.present(number, at, at.plusSeconds(10));
        game.startAnswering(at.plusSeconds(1), game.isTimerEnabled() ? at.plusSeconds(31) : null);
        games.flush();
    }

    private void answer(GameSession game, boolean correct, Instant at) {
        var score = new GameScoringService().calculate(game.getRuleSet(), game.getCurrentQuestionNumber(), correct);
        var answer = new GameAnswer(game, correct ? "B" : "A", "B",
                correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG,
                score.score(), score.guaranteedScore(), score.won(), at);
        entities.persist(answer); game.applyAnswer(answer); games.flush();
    }

    private UUID finished(UUID player, boolean timed, GameSessionResult result, Instant end) {
        return finished(player, rule, timed, result, end);
    }

    private UUID finished(UUID player, UUID ruleId, boolean timed, GameSessionResult result, Instant end) {
        return new TransactionTemplate(transactions).execute(tx -> {
            Instant start = end.minusSeconds(result == GameSessionResult.INACTIVITY ? 123 : 10);
            var game = create(player, ruleId, timed, start);
            if (result == GameSessionResult.ABANDONED) game.finishAbandoned(end);
            else {
                activate(game, 1, start);
                if (result == GameSessionResult.LOST) answer(game, false, end);
                else {
                    boolean single = game.getRuleSet().getQuestionCount() == 1;
                    answer(game, true, single ? end : start.plusSeconds(3));
                    switch (result) {
                        case WON -> { if (!single) { activate(game, 2, start.plusSeconds(4)); answer(game, true, end); } }
                        case STOPPED -> game.finishStopped(end);
                        case INACTIVITY -> game.finishInactivity(game.getInactivityExpiresAt());
                        default -> throw new AssertionError("Unexpected fixture result");
                    }
                }
            }
            games.flush(); return game.getId();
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

    private Page<LeaderboardEntrySnapshot> page(UUID ruleId, boolean timed, Instant start, Instant end, int page, int size) {
        return new TransactionTemplate(transactions).execute(tx -> boards.findPage(ruleId, timed, start, end, page, size));
    }

    private Page<LeaderboardEntrySnapshot> board() { return page(rule, true, null, null, 0, 20); }

    private void status(UUID player, AccountStatus status) {
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                entities.find(Player.class, player).getAccount().changeStatus(status, NOW));
    }

    private void link(UUID player) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var account = new Account(player + "@upgrade.test", "fixture-hash", AccountRole.PLAYER, NOW);
            entities.persist(account); entities.find(Player.class, player).linkAccount(account, NOW);
        });
    }

    @Test void onlyApprovedResultsAndActivePlayerAccountsAppearWithSafeExactMetadataAndNoWrites() {
        UUID won = finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(50));
        UUID stopped = finished(other, true, GameSessionResult.STOPPED, NOW.minusSeconds(30));
        UUID loser = actor("PLAYER"); UUID lost = finished(loser, true, GameSessionResult.LOST, NOW.minusSeconds(10));
        finished(loser, true, GameSessionResult.INACTIVITY, NOW.minusSeconds(20));
        finished(actor("PLAYER"), true, GameSessionResult.ABANDONED, NOW.minusSeconds(20));
        finished(actor("PLAYER"), true, GameSessionResult.INACTIVITY, NOW.minusSeconds(20));
        finished(actor("GUEST"), true, GameSessionResult.WON, NOW.minusSeconds(100));
        finished(actor("ADMIN"), true, GameSessionResult.WON, NOW.minusSeconds(100));
        UUID locked = actor("PLAYER"); finished(locked, true, GameSessionResult.WON, NOW.minusSeconds(100)); status(locked, AccountStatus.LOCKED);
        var before = snapshot(); var result = board();
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(won, stopped, lost);
        assertThat(result.getTotalElements()).isEqualTo(3);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::rank).containsExactly(1L, 2L, 3L);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::score).containsExactly(300L, 100L, 0L);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::playerId).containsExactly(owner, other, loser);
        assertThat(result.getContent().getFirst().finishedAt()).isEqualTo(NOW.minusSeconds(50));
        assertThat(result.getContent().getFirst().nickname()).isEqualTo("Board PLAYER");
        assertThat(result.getContent().getFirst().avatarCode()).isEqualTo(AvatarCode.AVATAR_01);
        assertThat(json.writeValueAsString(result.getContent())).doesNotContain("Hidden question", "Hidden explanation",
                "correctOption", "password", "credential", "email", "accountId", "audioUrl");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void oneBestRunUsesScoreThenTheTimeOfThatSameRunRatherThanUnrelatedMinimumTime() {
        finished(owner, true, GameSessionResult.STOPPED, NOW.minusSeconds(100));
        UUID best = finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(50));
        finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(20));
        UUID earlier = finished(other, true, GameSessionResult.WON, NOW.minusSeconds(80));
        var before = snapshot(); var result = board();
        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(earlier, best);
        assertThat(result.getContent().get(1).finishedAt()).isEqualTo(NOW.minusSeconds(50));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void uuidBreaksExactRunAndBoardTiesInTheDatabaseWithoutDuplicatePlayers() {
        UUID a = finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(50));
        UUID b = finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(50));
        UUID c = finished(other, true, GameSessionResult.WON, NOW.minusSeconds(50));
        UUID winner = List.of(a, b).stream().min(Comparator.comparing(UUID::toString)).orElseThrow();
        var expected = List.of(winner, c).stream().sorted(Comparator.comparing(UUID::toString)).toList();
        var result = board();
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactlyElementsOf(expected);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::playerId).doesNotHaveDuplicates();
        assertThat(result.getTotalElements()).isEqualTo(2);
    }

    @Test void timingAndRuleVersionsAreFilteredBeforeWinnerSelectionAndScoresRemainLong() {
        UUID timed = finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(50));
        UUID untimed = finished(owner, false, GameSessionResult.STOPPED, NOW.minusSeconds(60));
        UUID alternate = new TransactionTemplate(transactions).execute(tx -> {
            var saved = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(Long.MAX_VALUE, true)), 10, 120, true, true, true), BASE);
            entities.persist(saved); return saved.getId();
        });
        UUID huge = finished(owner, alternate, true, GameSessionResult.WON, NOW.minusSeconds(70));
        var before = snapshot();
        assertThat(board().getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(timed);
        assertThat(page(rule, false, null, null, 0, 20).getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(untimed);
        var alt = page(alternate, true, null, null, 0, 20);
        assertThat(alt.getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(huge);
        assertThat(alt.getContent().getFirst().score()).isEqualTo(Long.MAX_VALUE);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @EnumSource(value = LeaderboardPeriod.class, names = {"DAY", "WEEK"})
    void halfOpenVietnamPeriodIsAppliedBeforeChoosingEachPlayersBestRun(LeaderboardPeriod period) {
        var criteria = new LeaderboardCriteriaService(Clock.fixed(NOW, ZoneOffset.UTC)).resolve(period, true, 0, 20);
        Instant start = criteria.periodStart(); Instant end = criteria.periodEnd();
        finished(owner, true, GameSessionResult.WON, start.minusNanos(1000));
        UUID inside = finished(owner, true, GameSessionResult.STOPPED, start);
        finished(other, true, GameSessionResult.WON, end);
        UUID last = finished(actor("PLAYER"), true, GameSessionResult.WON, end.minusNanos(1000));
        var before = snapshot(); var result = page(rule, true, start, end, 0, 20);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(last, inside);
        assertThat(result.getContent()).extracting(LeaderboardEntrySnapshot::score).containsExactly(300L, 100L);
        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getContent().get(1).finishedAt()).isEqualTo(start);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void stablePagesUseGlobalOrdinalRanksAndRetainTotalOnEmptyTailAndMaximumOffset() {
        var expected = new ArrayList<UUID>();
        for (UUID player : List.of(owner, other, actor("PLAYER"))) expected.add(finished(player, true, GameSessionResult.WON, NOW.minusSeconds(50)));
        expected.sort(Comparator.comparing(UUID::toString));
        var collected = new ArrayList<LeaderboardEntrySnapshot>(); var before = snapshot();
        for (int number = 0; number < 2; number++) {
            var result = page(rule, true, null, null, number, 2);
            assertThat(result.getTotalElements()).isEqualTo(3); assertThat(result.getTotalPages()).isEqualTo(2);
            collected.addAll(result.getContent());
        }
        assertThat(collected).extracting(LeaderboardEntrySnapshot::sessionId).containsExactlyElementsOf(expected);
        assertThat(collected).extracting(LeaderboardEntrySnapshot::rank).containsExactly(1L, 2L, 3L);
        for (int number : List.of(2, 10000)) {
            var tail = page(rule, true, null, null, number, number == 2 ? 2 : 100);
            assertThat(tail.getContent()).isEmpty(); assertThat(tail.getTotalElements()).isEqualTo(3);
            if (number == 10000) assertThat(tail.getPageable().getOffset()).isEqualTo(1000000);
        }
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void emptyBoardReturnsNoSentinelEntryAndZeroCount() {
        var before = snapshot(); var result = board();
        assertThat(result.getContent()).isEmpty(); assertThat(result.getTotalElements()).isZero();
        assertThat(result.getTotalPages()).isZero(); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void guestUpgradeCurrentProfileAndAccountMembershipChangesUseTheStablePlayerIdentity() {
        UUID guest = actor("GUEST"); UUID game = finished(guest, true, GameSessionResult.WON, NOW.minusSeconds(20));
        assertThat(board().getContent()).isEmpty(); link(guest);
        assertThat(board().getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(game);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> entities.find(Player.class, guest).updateProfile("Renamed board", AvatarCode.AVATAR_02, NOW));
        var row = board().getContent().getFirst();
        assertThat(row.playerId()).isEqualTo(guest); assertThat(row.nickname()).isEqualTo("Renamed board");
        assertThat(row.avatarCode()).isEqualTo(AvatarCode.AVATAR_02);
        status(guest, AccountStatus.LOCKED); assertThat(board().getContent()).isEmpty();
        status(guest, AccountStatus.ACTIVE); assertThat(board().getTotalElements()).isEqualTo(1);
        var before = snapshot(); assertThat(board().getContent().getFirst().sessionId()).isEqualTo(game);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @EnumSource(value = GameSessionPhase.class,
            names = {"CREATED", "PRESENTING", "QUESTION_ACTIVE", "BETWEEN_QUESTIONS"})
    void allActivePhasesAndOverdueRunsStayExcludedWithoutReconciliation(GameSessionPhase phase) {
        boolean timed = phase != GameSessionPhase.QUESTION_ACTIVE;
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = create(owner, rule, timed, NOW.minusSeconds(500));
            if (phase == GameSessionPhase.PRESENTING) game.present(1, NOW.minusSeconds(500), NOW.minusSeconds(490));
            if (phase == GameSessionPhase.QUESTION_ACTIVE || phase == GameSessionPhase.BETWEEN_QUESTIONS) {
                activate(game, 1, NOW.minusSeconds(500));
                if (phase == GameSessionPhase.BETWEEN_QUESTIONS) answer(game, true, NOW.minusSeconds(497));
            }
        });
        var before = snapshot(); var result = page(rule, timed, null, null, 0, 20);
        assertThat(result.getContent()).isEmpty(); assertThat(result.getTotalElements()).isZero();
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"rule", "negativePage", "largePage", "smallSize", "largeSize", "startOnly", "endOnly", "equal", "reversed"})
    void invalidInternalScopeOrBoundsCannotExecuteAnUnboundedRead(String invalid) {
        UUID version = invalid.equals("rule") ? null : rule;
        int page = invalid.equals("negativePage") ? -1 : invalid.equals("largePage") ? 10001 : 0;
        int size = invalid.equals("smallSize") ? 0 : invalid.equals("largeSize") ? 101 : 20;
        Instant start = List.of("startOnly", "equal", "reversed").contains(invalid) ? NOW : null;
        Instant end = invalid.equals("equal") ? NOW : invalid.equals("reversed") ? NOW.minusSeconds(1) : invalid.equals("endOnly") ? NOW : null;
        var before = snapshot();
        assertThatThrownBy(() -> page(version, true, start, end, page, size)).hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    private void await(CountDownLatch latch) {
        try { if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Bounded SQL coordination timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }

    @Test void jdbcSharesTheJpaCallerTransactionWithoutLeakingUncommittedRowsOrKeepingRolledBackGames() throws Exception {
        var before = snapshot();
        var flushed = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                UUID game = finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(10));
                var own = boards.findPage(rule, true, null, null, 0, 20);
                assertThat(own.getTotalElements()).isEqualTo(1);
                assertThat(own.getContent()).extracting(LeaderboardEntrySnapshot::sessionId).containsExactly(game);
                flushed.countDown(); await(release); tx.setRollbackOnly();
            }));
            await(flushed);
            // This read must complete while the writer still holds the uncommitted game transaction.
            var outside = executor.submit(this::board).get(3, TimeUnit.SECONDS);
            assertThat(outside.getContent()).isEmpty(); assertThat(outside.getTotalElements()).isZero();
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(board().getContent()).isEmpty(); assertThat(snapshot()).isEqualTo(before);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @SuppressWarnings("unchecked")
    @ParameterizedTest @ValueSource(strings = {"finish", "lock", "profile", "upgrade"})
    void oneExecutedStatementKeepsPageAndCountCoherentAcrossAConcurrentCommit(String change) throws Exception {
        finished(owner, true, GameSessionResult.WON, NOW.minusSeconds(10));
        UUID guest = change.equals("upgrade") ? actor("GUEST") : null;
        if (guest != null) finished(guest, true, GameSessionResult.WON, NOW.minusSeconds(15));
        UUID pending = change.equals("finish") ? new TransactionTemplate(transactions).execute(tx -> create(other, rule, true, NOW.minusSeconds(20)).getId()) : null;
        var before = board();
        var executed = new CountDownLatch(1); var release = new CountDownLatch(1); var statements = new AtomicInteger();
        var intercepted = spy(jdbc);
        doAnswer(call -> {
            statements.incrementAndGet();
            ResultSetExtractor<Page<LeaderboardEntrySnapshot>> extractor = call.getArgument(2);
            return jdbc.query(call.getArgument(0, String.class), call.getArgument(1, PreparedStatementSetter.class), rows -> {
                executed.countDown(); await(release); return extractor.extractData(rows);
            });
        }).when(intercepted).query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class));
        var reader = new LeaderboardRepository(intercepted);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var waiting = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> reader.findPage(rule, true, null, null, 0, 20)));
            await(executed);
            switch (change) {
                case "finish" -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    var game = entities.find(GameSession.class, pending);
                    activate(game, 1, NOW.minusSeconds(20)); answer(game, true, NOW.minusSeconds(18));
                    activate(game, 2, NOW.minusSeconds(15)); answer(game, true, NOW.minusSeconds(12));
                });
                case "lock" -> status(owner, AccountStatus.LOCKED);
                case "profile" -> new TransactionTemplate(transactions).executeWithoutResult(tx ->
                        entities.find(Player.class, owner).updateProfile("Concurrent profile", AvatarCode.AVATAR_03, NOW));
                case "upgrade" -> link(guest);
                default -> throw new AssertionError("Unexpected commit");
            }
            release.countDown();
            var observed = waiting.get(5, TimeUnit.SECONDS);
            assertThat(observed.getContent()).containsExactlyElementsOf(before.getContent());
            assertThat(observed.getTotalElements()).isEqualTo(before.getTotalElements());
            assertThat(statements.get()).isEqualTo(1);
            var after = board();
            if (change.equals("lock")) { assertThat(after.getContent()).isEmpty(); assertThat(after.getTotalElements()).isZero(); }
            else if (change.equals("profile")) { assertThat(after.getTotalElements()).isEqualTo(1); assertThat(after.getContent().getFirst().nickname()).isEqualTo("Concurrent profile"); }
            else { assertThat(after.getTotalElements()).isEqualTo(2); assertThat(after.getContent()).extracting(LeaderboardEntrySnapshot::playerId).containsExactly(change.equals("finish") ? other : guest, owner); }
            verify(intercepted, times(1)).query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class));
            verifyNoMoreInteractions(intercepted);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }
}
