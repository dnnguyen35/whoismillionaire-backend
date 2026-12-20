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
import com.whoisthegambleking.backend.mapper.GameExitMapper;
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
class GameHistoryIntegrationTest extends AuthenticationHttpSupport {
    private static final Instant BASE = NOW.minusSeconds(1000);
    @Autowired private GameHistoryService history;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameSessionRepository games;
    @Autowired private GameExitMapper mapper;
    @Autowired private GuestUpgradeAuthenticationService upgrades;
    private PlayerPrincipal owner;
    private PlayerPrincipal other;
    private UUID rule;
    private UUID won;
    private UUID abandoned;
    private UUID foreign;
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F37_2_HISTORY')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F37_2_HISTORY'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F37_2_HISTORY_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, time(BASE), time(BASE));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = UuidCreator.getTimeOrderedEpoch(BASE);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,'VN','Private history question','A','B','C','D','B','Private explanation',?,?,?)
                    """, version, question, number, category, subcategory, "history_service_" + number, "a".repeat(64), time(BASE));
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "history_service_" + number));
        }
        won = finish(owner, true, true, NOW.minusSeconds(100));
        abandoned = finish(owner, false, false, NOW.minusSeconds(80));
        foreign = finish(other, true, true, NOW.minusSeconds(60));
    }

    private OffsetDateTime time(Instant at) { return at.atOffset(ZoneOffset.UTC); }

    private GameSession create(PlayerPrincipal actor, boolean timed, Instant at) {
        var game = new GameSession(entities.getReference(Player.class, actor.playerId()),
                entities.getReference(GameRuleSet.class, rule), timed, new UUID(0, sessions.size() + 1), selected, at);
        sessions.add(game.getId()); games.insert(game); games.flush(); return game;
    }

    private UUID finish(PlayerPrincipal actor, boolean timed, boolean winner, Instant at) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = create(actor, timed, at);
            if (!winner) game.finishAbandoned(at.plusSeconds(10));
            else for (int number = 1; number <= 2; number++) {
                Instant start = at.plusSeconds((number - 1) * 5L);
                game.present(number, start, start.plusSeconds(10));
                game.startAnswering(start, start.plusSeconds(30)); games.flush();
                var answer = new GameAnswer(game, "B", "B", GameAnswerOutcome.CORRECT,
                        number == 1 ? 100 : 300, 100, number == 2, start.plusSeconds(2));
                entities.persist(answer); game.applyAnswer(answer); games.flush();
            }
            games.flush(); return game.getId();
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

    @Test void proxiedServiceReturnsOnlyOwnedSafeMetadataAndFilteredEmptyPagesWithoutWrites() {
        var before = snapshot(); var result = history.list(owner, null, null, 0, 20);
        assertThat(result.totalElements()).isEqualTo(2);
        assertThat(result.content()).extracting(r -> r.sessionId()).containsExactly(abandoned, won);
        assertThat(result.content()).extracting(r -> r.won()).containsExactly(false, true);
        assertThat(result.content()).extracting(r -> r.timerEnabled()).containsExactly(false, true);
        assertThat(result.content().get(1).score()).isEqualTo(300);
        assertThat(history.list(other, null, null, 0, 20).content()).extracting(r -> r.sessionId()).containsExactly(foreign);
        var filtered = history.list(owner, false, GameSessionResult.ABANDONED, 0, 1);
        assertThat(filtered.totalElements()).isEqualTo(1); assertThat(filtered.content().getFirst().sessionId()).isEqualTo(abandoned);
        assertThat(history.list(owner, null, GameSessionResult.LOST, 0, 20).content()).isEmpty();
        assertThat(json.writeValueAsString(result)).doesNotContain("Private history question", "Private explanation",
                "correctAnswer", "correctOption", "password", "credential", "authSessionId", "audioUrl");
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void readingHistoryDoesNotFinalizeAnOverdueActiveGameOrWriteATimeout() {
        UUID active = new TransactionTemplate(transactions).execute(tx -> {
            var game = create(owner, true, NOW.minusSeconds(40));
            game.present(1, NOW.minusSeconds(40), NOW.minusSeconds(30));
            game.startAnswering(NOW.minusSeconds(40), NOW.minusSeconds(10)); return game.getId();
        });
        var before = snapshot();
        assertThat(history.list(owner, null, null, 0, 20).totalElements()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, active)).isEqualTo("QUESTION_ACTIVE");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "foreignFamily", "foreignAccount"})
    void persistedIdentityAndFamilyChangesDenyAccessBeforeAnyHistoryIsReturned(String changed) {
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
        error(() -> history.list(denied, null, null, 0, 20), expected);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void actualGuestUpgradeKeepsHistoryAndRetiresTheOldGuestIdentity() {
        var original = history.list(owner, null, null, 0, 20);
        var upgraded = upgrades.upgrade(owner, "history-upgraded@example.test", PASSWORD);
        assertThat(upgraded.player().playerId()).isEqualTo(owner.playerId());
        UUID account = jdbc.queryForObject("SELECT account_id FROM players WHERE id=?", UUID.class, owner.playerId());
        var linked = new PlayerPrincipal(owner.playerId(), PrincipalType.ACCOUNT, account, upgraded.authSessionId(), AccountRole.PLAYER);
        var before = snapshot();
        assertThat(history.list(linked, null, null, 0, 20)).isEqualTo(original);
        error(() -> history.list(owner, null, null, 0, 20), ErrorCode.FORBIDDEN);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked", "expiry"})
    void observedIdentityWaitRefreshesCachedStateAndSamplesTheFreshClock(String change) throws Exception {
        var actor = change.equals("locked") ? other : owner;
        var before = snapshot(); var now = new AtomicReference<>(NOW);
        var clock = mock(Clock.class); when(clock.instant()).thenAnswer(call -> now.get());
        var waitingService = new GameHistoryService(identities, families, credentials, games, mapper, clock);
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
                        preloaded.countDown(); return waitingService.list(actor, null, null, 0, 20);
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
