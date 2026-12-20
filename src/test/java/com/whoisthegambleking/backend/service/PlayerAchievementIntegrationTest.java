package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerAchievementMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Actual service proxy, identity/family locks, query and MapStruct; no HTTP or external services. */
class PlayerAchievementIntegrationTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(1000);
    @Autowired private PlayerAchievementService achievements;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameSessionRepository games;
    @Autowired private PlayerAchievementMapper mapper;
    @Autowired private GuestUpgradeAuthenticationService upgrades;
    private PlayerPrincipal owner;
    private PlayerPrincipal other;
    private UUID rule;
    private UUID alternateRule;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final List<UUID> sessions = new ArrayList<>();

    private PlayerPrincipal actor(boolean account) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player(account ? "Account history" : "Guest history", AvatarCode.AVATAR_01, BASE);
            Account linked = null;
            if (account) {
                linked = new Account("history-owner@example.test", "fixture-hash", AccountRole.PLAYER, BASE);
                entities.persist(linked); player.linkAccount(linked, BASE);
            }
            entities.persist(player);
            var kind = account ? PrincipalType.ACCOUNT : PrincipalType.GUEST;
            var family = new AuthSession(player, kind, BASE, NOW.plusSeconds(3600)); entities.persist(family);
            return new PlayerPrincipal(player.getId(), kind, account ? linked.getId() : null, family.getId(),
                    account ? AccountRole.PLAYER : null);
        });
    }

    @BeforeEach void fixtures() {
        owner = actor(false); other = actor(true);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                    10, 120, true, true, true), BASE);
            entities.persist(rules); rule = rules.getId();
        });
        jdbc.update("INSERT INTO categories(code) VALUES ('F37_4_SUMMARY')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F37_4_SUMMARY'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F37_4_SUMMARY_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(BASE), time(BASE));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(BASE);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Private history question','A','B','C','D','B','Private explanation',?,?,?)
                    """, version, question, number, category, subcategory, "achievement_" + number, "a".repeat(64), time(BASE));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "achievement_" + number));
        }
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(900L, true)), 10, 120, true, true, true), BASE);
            entities.persist(rules); alternateRule = rules.getId();
        });
        for (boolean timed : List.of(true, false)) {
            for (var outcome : GameSessionResult.values()) finish(owner, timed, outcome, rule);
            finish(owner, timed, GameSessionResult.WON, rule); // Repeated wins count, best remains MAX, not SUM.
        }
        finish(owner, true, GameSessionResult.WON, alternateRule);
        finish(other, true, GameSessionResult.WON, alternateRule);

    }

    private OffsetDateTime time(Instant at) { return at.atOffset(ZoneOffset.UTC); }

    private GameSession create(PlayerPrincipal actor, boolean timed, Instant at) {
        return create(actor, timed, at, rule);
    }

    private GameSession create(PlayerPrincipal actor, boolean timed, Instant at, UUID ruleId) {
        var saved = entities.getReference(GameRuleSet.class, ruleId);
        var game = new GameSession(entities.getReference(Player.class, actor.playerId()), saved, timed,
                new UUID(0, sessions.size() + 1), selected.subList(0, saved.getQuestionCount()), at);
        sessions.add(game.getId()); games.insert(game); games.flush(); return game;
    }

    private void answer(GameSession game, int number, boolean correct, boolean won, Instant at) {
        game.present(number, at, at.plusSeconds(10));
        game.startAnswering(at, game.isTimerEnabled() ? at.plusSeconds(30) : null);
        games.flush();
        long score = correct ? game.getRuleSet().getLevels().get(number - 1).getScore() : 0;
        var answer = new GameAnswer(game, correct ? "B" : "A", "B",
                correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG,
                score, correct ? 100 : 0, won, at.plusSeconds(2));
        entities.persist(answer); game.applyAnswer(answer); games.flush();
    }

    private void finish(PlayerPrincipal actor, boolean timed, GameSessionResult outcome, UUID ruleId) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            Instant at = NOW.minusSeconds(300);
            var game = create(actor, timed, at, ruleId);
            if (outcome == GameSessionResult.ABANDONED) game.finishAbandoned(at.plusSeconds(10));
            else if (outcome == GameSessionResult.LOST) answer(game, 1, false, false, at);
            else {
                int count = game.getRuleSet().getQuestionCount();
                answer(game, 1, true, count == 1 && outcome == GameSessionResult.WON, at);
                switch (outcome) {
                    case WON -> { if (count > 1) answer(game, 2, true, true, at.plusSeconds(5)); }
                    case STOPPED -> game.finishStopped(at.plusSeconds(10));
                    case INACTIVITY -> game.finishInactivity(game.getInactivityExpiresAt());
                    default -> throw new AssertionError("Unexpected fixture outcome");
                }
            }
            games.flush();
        });
    }

    @AfterEach void removeOnlyOwnedFixtures() {
        for (UUID session : sessions) {
            jdbc.update("DELETE FROM game_answers WHERE session_id=?", session);
            jdbc.update("""
                    UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,
                        presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,
                        last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE id=?
                    """, session);
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", session);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", session);
        }
        for (var question : selected) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question.questionId());
            jdbc.update("DELETE FROM questions WHERE id=?", question.questionId());
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    @Test void aggregateSeparatesOwnersTimingAndImmutableLaddersAndCountsEveryTerminalResultWithoutWrites() {
        var before = snapshot(); var result = achievements.summary(owner);
        assertThat(result).extracting(r -> r.timerEnabled()).containsExactly(true, false);
        var timed = result.getFirst(); var untimed = result.get(1);
        assertThat(timed.completedCount()).isEqualTo(7); assertThat(timed.winCount()).isEqualTo(3);
        assertThat(untimed.completedCount()).isEqualTo(6); assertThat(untimed.winCount()).isEqualTo(2);
        assertThat(timed.rules()).extracting(r -> r.ruleSetId()).isSortedAccordingTo(java.util.Comparator.comparing(UUID::toString));
        var regular = timed.rules().stream().filter(r -> r.ruleSetId().equals(rule)).findFirst().orElseThrow();
        var alternate = timed.rules().stream().filter(r -> r.ruleSetId().equals(alternateRule)).findFirst().orElseThrow();
        assertThat(regular.questionCount()).isEqualTo(2); assertThat(regular.completedCount()).isEqualTo(6);
        assertThat(regular.winCount()).isEqualTo(2); assertThat(regular.bestScore()).isEqualTo(300);
        assertThat(alternate.questionCount()).isEqualTo(1); assertThat(alternate.completedCount()).isEqualTo(1);
        assertThat(alternate.winCount()).isEqualTo(1); assertThat(alternate.bestScore()).isEqualTo(900);
        assertThat(untimed.rules()).containsExactly(regular);
        var foreign = achievements.summary(other);
        assertThat(foreign.getFirst().rules()).containsExactly(alternate);
        assertThat(foreign.getFirst().completedCount()).isEqualTo(1);
        assertThat(foreign.get(1).rules()).isEmpty();
        assertThat(json.writeValueAsString(result)).doesNotContain("Private history question", "Private explanation",
                "correctAnswer", "correctOption", "password", "credential", "authSessionId", "audioUrl");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void aNonwinningCompletedRunStillContributesItsAwardedBestScore() {
        var stopped = actor(false);
        finish(stopped, false, GameSessionResult.STOPPED, rule);
        var before = snapshot(); var result = achievements.summary(stopped);
        assertThat(result.getFirst().completedCount()).isZero();
        var untimed = result.get(1);
        assertThat(untimed.completedCount()).isEqualTo(1); assertThat(untimed.winCount()).isZero();
        assertThat(untimed.rules()).hasSize(1);
        assertThat(untimed.rules().getFirst().bestScore()).isEqualTo(100);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void emptyOwnerHasTwoZeroGroupsAndNoInventedRuleOrBestScore() {
        var empty = actor(false); var before = snapshot();
        assertThat(achievements.summary(empty)).allSatisfy(group -> {
            assertThat(group.completedCount()).isZero(); assertThat(group.winCount()).isZero();
            assertThat(group.rules()).isEmpty();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void readingSummaryDoesNotFinalizeOverdueActiveGamesOrCountTheirProvisionalScore() {
        var beforeActive = achievements.summary(owner);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = create(owner, true, NOW.minusSeconds(500));
            answer(game, 1, true, false, NOW.minusSeconds(500));
        });
        var before = snapshot();
        assertThat(achievements.summary(owner)).isEqualTo(beforeActive);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void repositoryRejectsAnOwnerlessAggregateBeforeReturningAnyRows() {
        var before = snapshot();
        var failure = org.assertj.core.api.Assertions.catchThrowable(() ->
                new TransactionTemplate(transactions).execute(tx -> games.findAchievementsByPlayerId(null)));
        assertThat(failure).hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "foreignFamily", "foreignAccount"})
    void persistedIdentityAndFamilyChangesDenyAccessBeforeAnySummaryIsReturned(String changed) {
        PlayerPrincipal principal = owner; ErrorCode expected = ErrorCode.UNAUTHENTICATED;
        if (changed.equals("revoked")) new TransactionTemplate(transactions).executeWithoutResult(tx ->
                entities.find(AuthSession.class, owner.authSessionId()).revoke(NOW));
        if (changed.equals("locked")) {
            principal = other; expected = ErrorCode.FORBIDDEN;
            new TransactionTemplate(transactions).executeWithoutResult(tx -> entities.find(Account.class, other.accountId()).changeStatus(AccountStatus.LOCKED, NOW));
        }
        if (changed.equals("foreignFamily")) principal = new PlayerPrincipal(owner.playerId(), PrincipalType.GUEST, null, other.authSessionId(), null);
        if (changed.equals("foreignAccount")) {
            principal = new PlayerPrincipal(other.playerId(), PrincipalType.ACCOUNT, new UUID(0, 999), other.authSessionId(), AccountRole.PLAYER);
            expected = ErrorCode.FORBIDDEN;
        }
        var before = snapshot(); var denied = principal;
        error(() -> achievements.summary(denied), expected);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void actualGuestUpgradeKeepsSummaryAndRetiresTheOldGuestIdentity() {
        var original = achievements.summary(owner);
        var upgraded = upgrades.upgrade(owner, "history-upgraded@example.test", PASSWORD);
        assertThat(upgraded.player().playerId()).isEqualTo(owner.playerId());
        UUID account = jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, owner.playerId());
        var linked = new PlayerPrincipal(owner.playerId(), PrincipalType.ACCOUNT, account, upgraded.authSessionId(), AccountRole.PLAYER);
        var before = snapshot();
        assertThat(achievements.summary(linked)).isEqualTo(original);
        error(() -> achievements.summary(owner), ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "expiry"})
    void observedIdentityWaitRefreshesCachedStateAndSamplesTheFreshClock(String change) throws Exception {
        var actor = change.equals("locked") ? other : owner;
        var before = snapshot(); var now = new AtomicReference<>(NOW);
        var clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> now.get());
        var waitingService = new PlayerAchievementService(identities, families, credentials, games, mapper, clock);
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1); var preloaded = new CountDownLatch(1);
        var firstConnection = new AtomicInteger(); var secondConnection = new AtomicInteger();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                firstConnection.set(jdbc.queryForObject("SELECT SESSION_ID()", Integer.class));
                var player = identities.lock(actor);
                if (change.equals("locked")) player.getAccount().changeStatus(AccountStatus.LOCKED, NOW);
                else {
                    var family = credentials.lockCurrentFamily(actor.authSessionId(), actor.playerId()).orElseThrow();
                    if (change.equals("revoked")) family.revoke(NOW);
                }
                entities.flush(); locked.countDown();
                try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            var waiting = executor.submit(() -> {
                try {
                    return new TransactionTemplate(transactions).execute(tx -> {
                        secondConnection.set(jdbc.queryForObject("SELECT SESSION_ID()", Integer.class));
                        var stale = entities.find(Player.class, actor.playerId());
                        if (stale.getAccount() != null) assertThat(stale.getAccount().getStatus()).isEqualTo(AccountStatus.ACTIVE);
                        assertThat(families.findByIdAndPlayerId(actor.authSessionId(), actor.playerId()).orElseThrow().getRevokedAt()).isNull();
                        preloaded.countDown(); return waitingService.summary(actor);
                    });
                } catch (AppException e) { return e.getErrorCode(); }
            });
            assertThat(preloaded.await(2, TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE SESSION_ID=? AND BLOCKER_ID=?",
                            Integer.class, secondConnection.get(), firstConnection.get())).isEqualTo(1));
            if (change.equals("expiry")) now.set(NOW.plusSeconds(3600));
            release.countDown(); holder.get(5, TimeUnit.SECONDS);
            assertThat(waiting.get(5, TimeUnit.SECONDS)).isEqualTo(change.equals("locked") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        var after = snapshot(); String allowed = change.equals("locked") ? "ACCOUNTS" : change.equals("revoked") ? "AUTH_SESSIONS" : "";
        before.forEach((table, rows) -> { if (!table.equals(allowed)) assertThat(after.get(table)).as(table).isEqualTo(rows); });
    }
}
