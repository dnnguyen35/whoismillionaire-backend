package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import com.whoisthegambleking.backend.dto.response.LeaderboardResponse;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.LeaderboardRepository;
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
import com.whoisthegambleking.backend.mapper.LeaderboardMapper;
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
import org.springframework.transaction.TransactionDefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/** Actual service proxy, identity/family locks, query and MapStruct; no HTTP or external services. */
class LeaderboardIntegrationTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(1000);
    @Autowired private LeaderboardService leaderboard;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameSessionRepository games;
    @Autowired private LeaderboardMapper mapper;
    @Autowired private GuestUpgradeAuthenticationService upgrades;
    @Autowired private GameRuleActivationRepository activations;
    @Autowired private GameRuleRepository rules;
    @Autowired private LeaderboardRepository boards;
    private PlayerPrincipal owner;
    private PlayerPrincipal other;
    private UUID rule;
    private UUID alternateRule;
    private PlayerPrincipal admin;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final List<UUID> sessions = new ArrayList<>();

    private PlayerPrincipal actor(String role) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Leaderboard " + role, AvatarCode.AVATAR_01, BASE);
            Account account = null;
            if (!role.equals("GUEST")) {
                account = new Account(UuidCreator.getTimeOrderedEpoch(BASE) + "@leaderboard.test", "fixture-hash", AccountRole.valueOf(role), BASE);
                entities.persist(account); player.linkAccount(account, BASE);
            }
            entities.persist(player);
            var kind = account == null ? PrincipalType.GUEST : PrincipalType.ACCOUNT;
            var family = new AuthSession(player, kind, BASE, NOW.plusSeconds(2 * 86400)); entities.persist(family);
            return new PlayerPrincipal(player.getId(), kind, account == null ? null : account.getId(), family.getId(),
                    account == null ? null : account.getRole());
        });
    }

    @BeforeEach void fixtures() {
        owner = actor("GUEST"); other = actor("PLAYER"); admin = actor("ADMIN");
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var rules = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                    10, 120, true, true, false), BASE);
            entities.persist(rules); rule = rules.getId();
            var alternate = new GameRuleSet(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                    new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                    List.of(new GameRuleRequest.Level(900L, true)), 10, 120, true, true, true), BASE);
            entities.persist(alternate); alternateRule = alternate.getId();
            entities.find(GameRuleActivation.class, GameMode.CHALLENGE).activate(rules, BASE);
        });
        jdbc.update("INSERT INTO categories(code) VALUES ('F38_4_BOARD')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F38_4_BOARD'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F38_4_BOARD_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(BASE), time(BASE));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(BASE);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Private history question','A','B','C','D','B','Private explanation',?,?,?)
                    """, version, question, number, category, subcategory, "leaderboard_service_" + number, "a".repeat(64), time(BASE));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "leaderboard_service_" + number));
        }
        finish(owner, rule, true, NOW.minusSeconds(100));
        finish(other, rule, true, NOW.minusSeconds(60));
        finish(other, rule, false, NOW.minusSeconds(50));
        finish(admin, rule, true, NOW.minusSeconds(40));
        finish(other, alternateRule, true, NOW.minusSeconds(30));
    }

    private OffsetDateTime time(Instant at) { return at.atOffset(ZoneOffset.UTC); }

    private GameSession create(PlayerPrincipal actor, UUID ruleId, boolean timed, Instant at) {
        var saved = entities.getReference(GameRuleSet.class, ruleId);
        var game = new GameSession(entities.getReference(Player.class, actor.playerId()), saved, timed,
                new UUID(0, sessions.size() + 1), selected.subList(0, saved.getQuestionCount()), at);
        sessions.add(game.getId()); games.insert(game); games.flush(); return game;
    }

    private void finish(PlayerPrincipal actor, UUID ruleId, boolean timed, Instant at) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = create(actor, ruleId, timed, at);
            for (int number = 1; number <= game.getRuleSet().getQuestionCount(); number++) {
                Instant start = at.plusSeconds((number - 1) * 5L);
                game.present(number, start, start.plusSeconds(10));
                game.startAnswering(start.plusSeconds(1), timed ? start.plusSeconds(31) : null); games.flush();
                var score = new GameScoringService().calculate(game.getRuleSet(), number, true);
                var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT,
                        score.score(), score.guaranteedScore(), score.won(), start.plusSeconds(2));
                entities.persist(answer); game.applyAnswer(answer); games.flush();
            }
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

    private LeaderboardResponse list(PlayerPrincipal viewer) {
        return leaderboard.list(viewer, null, null, null, null, null);
    }

    private void safe(LeaderboardResponse response) {
        var value = json.readTree(json.writeValueAsString(response));
        assertThat(value.propertyNames()).containsExactlyInAnyOrder("mode", "ruleSetId", "questionCount", "timerEnabled",
                "period", "timeZone", "periodStart", "periodEnd", "entries");
        assertThat(value.get("entries").propertyNames()).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        for (var row : value.get("entries").get("content")) {
            assertThat(row.propertyNames()).containsExactlyInAnyOrder("rank", "playerId", "nickname", "avatarCode", "score", "finishedAt");
        }
        assertThat(value.toString()).doesNotContain("sessionId", "accountId", "authSessionId", "email", "password",
                "credential", "correctAnswer", "correctOption", "audioUrl", "Private history question", "Private explanation");
    }

    @ParameterizedTest @ValueSource(strings = {"GUEST", "PLAYER", "ADMIN"})
    void currentViewerRolesReadTheSameSafeBoardWhileOnlyActivePlayerAccountsAreRankedWithoutWrites(String role) {
        var viewer = role.equals("GUEST") ? owner : role.equals("PLAYER") ? other : admin;
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var active = create(owner, rule, true, NOW.minusSeconds(40));
            active.present(1, NOW.minusSeconds(40), NOW.minusSeconds(30));
            active.startAnswering(NOW.minusSeconds(40), NOW.minusSeconds(10));
        });
        var before = snapshot(); var response = list(viewer); safe(response);
        assertThat(response.mode()).isEqualTo(GameMode.CHALLENGE); assertThat(response.ruleSetId()).isEqualTo(rule);
        assertThat(response.questionCount()).isEqualTo(2); assertThat(response.timerEnabled()).isTrue();
        assertThat(response.period()).isEqualTo(LeaderboardPeriod.ALL_TIME);
        assertThat(response.timeZone()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(response.periodStart()).isNull(); assertThat(response.periodEnd()).isNull();
        assertThat(response.entries().totalElements()).isEqualTo(1);
        var row = response.entries().content().getFirst();
        assertThat(row.rank()).isEqualTo(1); assertThat(row.playerId()).isEqualTo(other.playerId());
        assertThat(row.nickname()).isEqualTo("Leaderboard PLAYER"); assertThat(row.score()).isEqualTo(300);
        var historical = leaderboard.list(viewer, alternateRule, null, null, 0, 20); safe(historical);
        assertThat(historical.ruleSetId()).isEqualTo(alternateRule); assertThat(historical.questionCount()).isEqualTo(1);
        assertThat(historical.entries().content().getFirst().score()).isEqualTo(900);
        var untimed = leaderboard.list(viewer, rule, false, LeaderboardPeriod.DAY, 0, 20);
        assertThat(untimed.timerEnabled()).isFalse(); assertThat(untimed.entries().totalElements()).isEqualTo(1);
        assertThat(untimed.entries().content().getFirst().playerId()).isEqualTo(other.playerId());
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void missingDefaultActivationDoesNotPreventExplicitHistoricalOrEmptySupportedBoards() {
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=NULL,activated_at=NULL,revision=0 WHERE mode='CHALLENGE'");
        var before = snapshot(); error(() -> list(owner), ErrorCode.GAME_RULE_UNAVAILABLE);
        var historical = leaderboard.list(owner, rule, null, null, null, null);
        assertThat(historical.ruleSetId()).isEqualTo(rule); assertThat(historical.entries().totalElements()).isEqualTo(1);
        var empty = leaderboard.list(owner, alternateRule, false, null, 10000, 100); safe(empty);
        assertThat(empty.entries().content()).isEmpty(); assertThat(empty.entries().totalElements()).isZero();
        assertThat(empty.entries().page()).isEqualTo(10000); assertThat(empty.entries().size()).isEqualTo(100);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "foreignFamily", "foreignAccount"})
    void persistedIdentityOrFamilyChangesDenyAnyBoardBeforeDataIsReturned(String changed) {
        PlayerPrincipal principal = owner; ErrorCode expected = ErrorCode.UNAUTHENTICATED;
        if (changed.equals("revoked")) new TransactionTemplate(transactions).executeWithoutResult(tx -> entities.find(AuthSession.class, owner.authSessionId()).revoke(NOW));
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
        error(() -> list(denied), expected); assertThat(snapshot()).isEqualTo(before);
    }

    @Test void actualGuestUpgradeMakesEarlierRunsRankableUnderTheSamePlayerWhileOldGuestIdentityIsDenied() {
        assertThat(list(owner).entries().totalElements()).isEqualTo(1);
        var upgraded = upgrades.upgrade(owner, "leaderboard-upgraded@example.test", PASSWORD);
        assertThat(upgraded.player().playerId()).isEqualTo(owner.playerId());
        UUID account = jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, owner.playerId());
        var linked = new PlayerPrincipal(owner.playerId(), PrincipalType.ACCOUNT, account, upgraded.authSessionId(), AccountRole.PLAYER);
        var before = snapshot(); var response = list(linked); safe(response);
        assertThat(response.entries().totalElements()).isEqualTo(2);
        assertThat(response.entries().content()).extracting(r -> r.playerId()).containsExactly(owner.playerId(), other.playerId());
        error(() -> list(owner), ErrorCode.FORBIDDEN); assertThat(snapshot()).isEqualTo(before);
    }

    private LeaderboardService custom(LeaderboardRepository repository, Clock clock) {
        return new LeaderboardService(identities, families, credentials, new LeaderboardCriteriaService(clock),
                activations, rules, repository, mapper, clock);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "expiry", "activation"})
    void observedAuthWaitRefreshesStateAndResolvesFreshClockAndActivationAfterRelease(String change) throws Exception {
        var actor = change.equals("locked") ? other : owner;
        var before = snapshot(); var now = new AtomicReference<>(NOW);
        var clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> now.get());
        var waitingService = custom(boards, clock);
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
                if (change.equals("activation")) entities.find(GameRuleActivation.class, GameMode.CHALLENGE)
                        .activate(entities.getReference(GameRuleSet.class, alternateRule), NOW);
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
                        assertThat(activations.findByMode(GameMode.CHALLENGE).orElseThrow().getRuleSet().getId()).isEqualTo(rule);
                        preloaded.countDown(); return waitingService.list(actor, null, null,
                                change.equals("activation") ? LeaderboardPeriod.DAY : null, null, null);
                    });
                } catch (AppException e) { return e.getErrorCode(); }
            });
            assertThat(preloaded.await(2, TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE SESSION_ID=? AND BLOCKER_ID=?",
                            Integer.class, secondConnection.get(), firstConnection.get())).isEqualTo(1));
            if (change.equals("expiry")) now.set(NOW.plusSeconds(2 * 86400));
            if (change.equals("activation")) now.set(Instant.parse("2026-12-07T17:00:00Z"));
            release.countDown(); holder.get(5, TimeUnit.SECONDS);
            var observed = waiting.get(5, TimeUnit.SECONDS);
            if (change.equals("activation")) {
                assertThat(observed).isInstanceOf(LeaderboardResponse.class); var response = (LeaderboardResponse) observed;
                assertThat(response.ruleSetId()).isEqualTo(alternateRule); assertThat(response.questionCount()).isEqualTo(1);
                assertThat(response.periodStart()).isEqualTo(Instant.parse("2026-12-07T17:00:00Z"));
                assertThat(response.periodEnd()).isEqualTo(Instant.parse("2026-12-08T17:00:00Z"));
                assertThat(response.entries().content()).isEmpty();
            } else assertThat(observed).isEqualTo(change.equals("locked") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
        var after = snapshot(); String allowed = change.equals("locked") ? "ACCOUNTS" : change.equals("revoked") ? "AUTH_SESSIONS"
                : change.equals("activation") ? "GAME_RULE_ACTIVATIONS" : "";
        before.forEach((table, rows) -> { if (!table.equals(allowed)) assertThat(after.get(table)).as(table).isEqualTo(rows); });
    }

    @Test void activationCommittedAfterSelectionDoesNotMixVersionMetadataOrRetargetTheCapturedQuery() {
        var switching = mock(LeaderboardRepository.class);
        when(switching.findPage(any(), anyBoolean(), any(), any(), anyInt(), anyInt())).thenAnswer(call -> {
            var update = new TransactionTemplate(transactions); update.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            update.executeWithoutResult(tx -> entities.find(GameRuleActivation.class, GameMode.CHALLENGE)
                    .activate(entities.getReference(GameRuleSet.class, alternateRule), NOW));
            return boards.findPage(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3), call.getArgument(4), call.getArgument(5));
        });
        var before = snapshot(); var service = custom(switching, Clock.fixed(NOW, ZoneOffset.UTC));
        var response = new TransactionTemplate(transactions).execute(tx -> service.list(owner, null, null, null, null, null));
        assertThat(response.ruleSetId()).isEqualTo(rule); assertThat(response.questionCount()).isEqualTo(2);
        assertThat(response.entries().content().getFirst().score()).isEqualTo(300);
        var next = list(owner); assertThat(next.ruleSetId()).isEqualTo(alternateRule);
        assertThat(next.questionCount()).isEqualTo(1); assertThat(next.entries().content().getFirst().score()).isEqualTo(900);
        var after = snapshot(); before.forEach((table, rows) -> { if (!table.equals("GAME_RULE_ACTIVATIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows); });
    }
}
