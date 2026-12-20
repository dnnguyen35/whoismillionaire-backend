package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

/** Real repositories/transactions with a controlled Clock and reused offline H2 context. */
class GamePresentationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PhoneFriendService phoneService;
    @Autowired private ExpertPanelService expertService;
    @Autowired private AudienceService audienceService;
    @Autowired private GameSessionCreationService creation;
    @Autowired private GamePresentationService presentation;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameSessionRepository games;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameFiftyFiftyUseRepository fiftyFiftyUses;
    @Autowired private GamePresentationMapper mapper;
    private PlayerPrincipal guest;
    private PlayerPrincipal member;
    private UUID ruleId;
    private long category;
    private long subcategory;
    private final List<Long> questionIds = new ArrayList<>();
    private final List<UUID> versionIds = new ArrayList<>();
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private PlayerPrincipal actor(boolean linked) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player(linked ? "Member" : "Guest", AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (linked) {
                account = new Account("presentation@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
                entities.persist(account); player.linkAccount(account, NOW);
            }
            entities.persist(player);
            var type = linked ? PrincipalType.ACCOUNT : PrincipalType.GUEST;
            var family = new AuthSession(player, type, NOW, NOW.plusSeconds(3600));
            entities.persist(family);
            return new PlayerPrincipal(player.getId(), type, account == null ? null : account.getId(), family.getId(),
                    linked ? AccountRole.PLAYER : null);
        });
    }

    private UUID activate(boolean defaultTimer) {
        UUID id = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, 86400, true, true, defaultTimer));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'",
                id, timestamp);
        return id;
    }

    @BeforeEach void committedCatalogRulesAndIdentities() {
        guest = actor(false); member = actor(true); ruleId = activate(true);
        jdbc.update("INSERT INTO categories(code) VALUES ('F23_SERVICE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F23_SERVICE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SHARED')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (String source : List.of("F23_SERVICE_Z", "F23_SERVICE_A")) {
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            versionIds.add(version(question, 1, questionIds.size()));
        }
    }

    private UUID version(long question, int number, int tier) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,?,?,?,?,'VN','Fixture question','A','B','C','D','A','Fixture explanation',?,?,?)
                """, id, question, number, tier, tier == 1 ? 1 : 4, category, subcategory,
                "presentation_" + tier, "a".repeat(64), timestamp);
        return id;
    }

    @AfterEach void removeOnlyOwnedGameAndCatalogFixtures() {
        for (PlayerPrincipal actor : new PlayerPrincipal[]{guest, member}) {
            if (actor == null) continue;
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", actor.playerId());
            jdbc.update("DELETE FROM game_answers WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", actor.playerId());
            jdbc.update("UPDATE game_sessions SET phase='CREATED',current_question_number=NULL,presented_at=NULL,presentation_expires_at=NULL,answer_started_at=NULL,expires_at=NULL,score=0,guaranteed_score=0,last_answered_at=NULL,inactivity_expires_at=NULL,result=NULL,finished_at=NULL WHERE player_id=?", actor.playerId());
            jdbc.update("DELETE FROM game_session_questions WHERE session_id IN (SELECT id FROM game_sessions WHERE player_id=?)", actor.playerId());
            jdbc.update("DELETE FROM game_sessions WHERE player_id=?", actor.playerId());
        }
        for (long question : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", question);
            jdbc.update("DELETE FROM questions WHERE id=?", question);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private GamePresentationResponse at(long seconds, Function<GamePresentationService, GamePresentationResponse> action) {
        return at(NOW.plusSeconds(seconds), action);
    }

    private GamePresentationResponse at(Instant now, Function<GamePresentationService, GamePresentationResponse> action) {
        var service = new GamePresentationService(identities, families, credentials, games, commands, fiftyFiftyUses, audienceService, phoneService, expertService, mapper, reconciliation,
                Clock.fixed(now, ZoneOffset.UTC));
        // Same real service logic and repositories; explicit outer TX allows advancing Clock without a new Spring context.
        return new TransactionTemplate(transactions).execute(tx -> action.apply(service));
    }

    private UUID game(PlayerPrincipal actor, boolean timed) { return creation.create(actor, UUID.randomUUID(), timed); }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void commitsAndReloadsOriginalReceiptsAfterEarlyStartAndCatalogChanges(boolean timed) {
        var actor = timed ? guest : member;
        UUID game = game(actor, timed); UUID open = UUID.randomUUID(); UUID start = UUID.randomUUID();
        var created = presentation.current(actor, game);
        assertThat(created.phase()).isEqualTo(GameSessionPhase.CREATED); assertThat(created.question()).isNull();
        var opened = presentation.open(actor, game, open, 1);
        var started = at(3, s -> s.startAnswering(actor, game, start, 1));
        assertThat(started.answerStartedAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(started.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(33) : null);
        assertThat(started.question().questionText()).isEqualTo("Fixture question");
        version(questionIds.getFirst(), 2, 1);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED',revision=revision+1 WHERE id=?", questionIds.getFirst());
        activate(false);
        var before = snapshot();
        assertThat(at(100, s -> s.open(actor, game, open, 1))).isEqualTo(opened);
        assertThat(at(100, s -> s.startAnswering(actor, game, start, 1))).isEqualTo(started);
        assertThat(snapshot()).isEqualTo(before); // Replay remains read-only even after the deadline.
        var current = at(100, s -> s.current(actor, game));
        assertThat(current.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(current.answerStartedAt()).isEqualTo(started.answerStartedAt());
        assertThat(current.expiresAt()).isEqualTo(started.expiresAt());
        assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(timed ? 3 : 2);
        var ids = jdbc.queryForList("SELECT id FROM game_presentation_commands WHERE session_id=?", UUID.class, game);
        assertThat(ids).hasSize(2).allSatisfy(id -> assertThat(id.version()).isEqualTo(7));
        assertThat(jdbc.queryForList("SELECT recorded_at FROM game_presentation_commands WHERE session_id=? ORDER BY recorded_at", OffsetDateTime.class, game))
                .containsExactly(timestamp, timestamp.plusSeconds(3));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void exactExpiryAndLateReloadNeverExtendAnswerWindow(boolean timed) {
        UUID game = game(guest, timed); UUID request = UUID.randomUUID();
        var opened = presentation.open(guest, game, request, 1);
        var activated = at(10, s -> s.current(guest, game));
        assertThat(activated.phase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
        assertThat(activated.answerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(activated.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(40) : null);
        var current = at(100, s -> s.current(guest, game));
        assertThat(current.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(current.answerStartedAt()).isEqualTo(activated.answerStartedAt());
        assertThat(current.expiresAt()).isEqualTo(activated.expiresAt());
        var before = snapshot();
        assertThat(at(101, s -> s.current(guest, game))).isEqualTo(current);
        assertThat(at(101, s -> s.open(guest, game, request, 1))).isEqualTo(opened);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game)).isEqualTo(1);
    }

    @Test void nanosecondCreationAndImmediateOpenSharePersistedPrecision() {
        Instant nanoTime = NOW.plusNanos(123456789);
        UUID game = new TransactionTemplate(transactions).execute(tx -> {
            var selected = List.of(new QuestionSelectionCandidate(questionIds.getFirst(), versionIds.getFirst(), 1, 1, subcategory, "presentation_1"),
                    new QuestionSelectionCandidate(questionIds.getLast(), versionIds.getLast(), 2, 4, subcategory, "presentation_2"));
            var saved = new GameSession(entities.getReference(Player.class, guest.playerId()),
                    entities.getReference(GameRuleSet.class, ruleId), true, UUID.randomUUID(), selected, nanoTime);
            games.insert(saved); games.flush(); return saved.getId();
        });
        UUID request = UUID.randomUUID();
        var opened = at(nanoTime, s -> s.open(guest, game, request, 1));
        assertThat(opened.presentedAt()).isEqualTo(nanoTime.truncatedTo(ChronoUnit.MICROS));
        assertThat(at(nanoTime, s -> s.open(guest, game, request, 1))).isEqualTo(opened);
        assertThat(jdbc.queryForObject("SELECT created_at FROM game_sessions WHERE id=?", OffsetDateTime.class, game).toInstant())
                .isEqualTo(opened.presentedAt());
    }

    @Test void firstLateCommandRejectsAndRollsBackThenReloadCommitsOriginalTimeout() {
        UUID game = game(guest, true);
        presentation.open(guest, game, UUID.randomUUID(), 1);
        var before = snapshot();
        assertThat(catchThrowableOfType(AppException.class,
                () -> at(100, s -> s.open(guest, game, UUID.randomUUID(), 1))).getErrorCode())
                .isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(catchThrowableOfType(AppException.class,
                () -> at(101, s -> s.startAnswering(guest, game, UUID.randomUUID(), 1))).getErrorCode())
                .isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
        var late = at(102, s -> s.current(guest, game));
        assertThat(late.phase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(late.answerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(late.expiresAt()).isEqualTo(NOW.plusSeconds(40));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
    }

    @Test void foreignOwnershipAndRevokedReplayCannotReadStoredReceipt() {
        UUID game = game(guest, true); UUID request = UUID.randomUUID();
        presentation.open(guest, game, request, 1);
        var before = snapshot();
        var foreign = catchThrowableOfType(AppException.class, () -> presentation.open(member, game, request, 1));
        assertThat(foreign.getErrorCode()).isEqualTo(ErrorCode.GAME_SESSION_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
        jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp, guest.authSessionId());
        before = snapshot();
        var revoked = catchThrowableOfType(AppException.class, () -> presentation.open(guest, game, request, 1));
        assertThat(revoked.getErrorCode()).isEqualTo(ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void failedReceiptWriteRollsBackTheCorrespondingPhaseChange(boolean opening) {
        UUID game = game(guest, true);
        if (!opening) presentation.open(guest, game, UUID.randomUUID(), 1);
        var before = snapshot(); String action = opening ? "OPEN_QUESTION" : "START_ANSWERING";
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT test_reject_presentation CHECK(action <> '" + action + "')");
        try {
            assertThatThrownBy(() -> at(3, s -> opening ? s.open(guest, game, UUID.randomUUID(), 1)
                    : s.startAnswering(guest, game, UUID.randomUUID(), 1))).isInstanceOf(DataIntegrityViolationException.class);
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT test_reject_presentation"); }
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void concurrentOpenCommandsCommitOneWindowAndReplayOrStoreEachRequest(boolean sameRequest) throws Exception {
        UUID game = game(guest, true); UUID first = UUID.randomUUID(); UUID second = sameRequest ? first : UUID.randomUUID();
        var results = this.<GamePresentationResponse>contend(guest.playerId(), List.of(() -> presentation.open(guest, game, first, 1),
                () -> presentation.open(guest, game, second, 1)));
        assertThat(results.getFirst()).isEqualTo(results.getLast());
        assertThat(results.getFirst().presentationExpiresAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game))
                .isEqualTo(sameRequest ? 1 : 2);
    }

    @Test void concurrentEarlyStartCommandsCannotResetOrExtendDeadline() throws Exception {
        UUID game = game(guest, false); presentation.open(guest, game, UUID.randomUUID(), 1);
        var results = this.<GamePresentationResponse>contend(guest.playerId(), List.of(() -> at(3, s -> s.startAnswering(guest, game, UUID.randomUUID(), 1)),
                () -> at(3, s -> s.startAnswering(guest, game, UUID.randomUUID(), 1))));
        assertThat(results.getFirst()).isEqualTo(results.getLast());
        assertThat(results.getFirst().answerStartedAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(results.getFirst().expiresAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(2);
    }

    @Test void authRevocationCommittedWhileFamilyLockWaitsIsRecheckedBeforeReplay() throws Exception {
        UUID game = game(guest, true); UUID request = UUID.randomUUID();
        presentation.open(guest, game, request, 1);
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                // The command waits at the family lock; no foreign game or receipt is read first.
                jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp, guest.authSessionId());
                locked.countDown(); waitFor(release);
            }));
            waitFor(locked);
            var reader = executor.submit(() -> catchThrowableOfType(AppException.class,
                    () -> presentation.open(guest, game, request, 1)));
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class)).isPositive());
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(reader.get(5, TimeUnit.SECONDS).getErrorCode()).isEqualTo(ErrorCode.UNAUTHENTICATED);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, game)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(1);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
}
