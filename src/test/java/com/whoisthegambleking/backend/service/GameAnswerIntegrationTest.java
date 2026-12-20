package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.UnexpectedRollbackException;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

/** Internal service commits, replay, rollback and observed H2 races. */
class GameAnswerIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PhoneFriendService phoneService;
    @Autowired private ExpertPanelService expertService;
    @Autowired private AudienceService audienceService;
    @Autowired private GameAnswerService submission;
    @Autowired private GameAnswerRepository answers;
    @Autowired private GameFiftyFiftyUseRepository fiftyFiftyUses;
    @Autowired private GameScoringService scoring;
    @Autowired private GameAnswerMapper answerMapper;
    @Autowired private GameSessionCreationService creation;
    @Autowired private GamePresentationService presentation;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository audiences;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GamePresentationCommandRepository commands;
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
                account = new Account("answer@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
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
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(200L, false)),
                10, 86400, true, true, defaultTimer));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,activated_at=?,revision=revision+1 WHERE mode='CHALLENGE'",
                id, timestamp);
        return id;
    }

    @BeforeEach void committedCatalogRulesAndIdentities() {
        guest = actor(false); member = actor(true); ruleId = activate(true);
        jdbc.update("INSERT INTO categories(code) VALUES ('F24_4_SERVICE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F24_4_SERVICE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SHARED')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (String source : List.of("F24_4_SERVICE_Z", "F24_4_SERVICE_A")) {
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
                "answer_" + tier, "a".repeat(64), timestamp);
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

    private GameAnswerService answerService(Clock clock) {
        return new GameAnswerService(identities, families, credentials, games, commands, answers, fiftyFiftyUses, audiences, scoring, answerMapper, reconciliation, clock);
    }

    private GameAnswerResponse submitAt(Instant now, PlayerPrincipal actor, UUID game, UUID request, int number, String option) {
        return new TransactionTemplate(transactions).execute(tx ->
                answerService(Clock.fixed(now, ZoneOffset.UTC)).submit(actor, game, request, number, option));
    }

    private GameAnswerResponse submitAt(long seconds, PlayerPrincipal actor, UUID game, UUID request, int number, String option) {
        return submitAt(NOW.plusSeconds(seconds), actor, game, request, number, option);
    }

    private void openAndStart(UUID game, PlayerPrincipal actor, int number, long seconds) {
        at(seconds, s -> s.open(actor, game, UUID.randomUUID(), number));
        at(seconds, s -> s.startAnswering(actor, game, UUID.randomUUID(), number));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void committedTwoQuestionRunKeepsScoreAndTimingOnReloadAndReplaysOriginalAnswerAfterFinishing(boolean timed) {
        var actor = timed ? guest : member;
        UUID game = game(actor, timed); openAndStart(game, actor, 1, 0);
        UUID firstRequest = UUID.randomUUID();
        var first = submitAt(5, actor, game, firstRequest, 1, "A");
        assertThat(first.score()).isEqualTo(100); assertThat(first.guaranteedScore()).isEqualTo(100);
        assertThat(first.phase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(first.outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
        var reload = at(6, s -> s.current(actor, game));
        assertThat(reload.phase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
        assertThat(reload.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
        var next = at(7, s -> s.open(actor, game, UUID.randomUUID(), 2));
        assertThat(next.phase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(next.answerStartedAt()).isNull(); assertThat(next.expiresAt()).isNull();
        assertThat(next.timerEnabled()).isEqualTo(timed);
        assertThat(jdbc.queryForObject("SELECT score FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(100);
        at(8, s -> s.startAnswering(actor, game, UUID.randomUUID(), 2));
        var last = submitAt(9, actor, game, UUID.randomUUID(), 2, timed ? "B" : "A");
        assertThat(last.phase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(last.won()).isEqualTo(!timed);
        assertThat(last.score()).isEqualTo(timed ? 100L : 200L);
        assertThat(last.guaranteedScore()).isEqualTo(100);
        assertThat(last.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(53) : null);
        var saved = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", game);
        assertThat(saved.get("RESULT")).isEqualTo(timed ? "LOST" : "WON");
        assertThat(saved.get("ACTIVE_PLAYER_ID")).isNull();
        assertThat(saved.get("FINISHED_AT")).isEqualTo(OffsetDateTime.ofInstant(NOW.plusSeconds(9), ZoneOffset.UTC));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(2);
        var before = snapshot();
        assertThat(submitAt(10, actor, game, firstRequest, 1, "A")).isEqualTo(first);
        assertThat(at(10, s -> s.current(actor, game)).phase()).isEqualTo(GameSessionPhase.FINISHED);
        var failure = catchThrowableOfType(AppException.class,
                () -> at(10, s -> s.open(actor, game, UUID.randomUUID(), 2)));
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(game(actor, timed)).isNotEqualTo(game); // Terminal release permits a fresh run.
    }

    @Test void savedRulesAndQuestionVersionRemainAuthoritativeAndSharedRequestsConflictBothWays() {
        UUID game = game(guest, true); UUID openRequest = UUID.randomUUID();
        at(0, s -> s.open(guest, game, openRequest, 1));
        at(1, s -> s.startAnswering(guest, game, UUID.randomUUID(), 1));
        UUID replacement = version(questionIds.getFirst(), 2, 1);
        jdbc.update("UPDATE question_versions SET correct_answer='D',explanation='New explanation' WHERE id=?", replacement);
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED' WHERE id=?", questionIds.getFirst());
        UUID newRule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(1, 30),
                new GameRuleRequest.Tier(1, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(1000L, true), new GameRuleRequest.Level(2000L, false)),
                10, 86400, true, true, true));
        jdbc.update("UPDATE game_rule_activations SET rule_set_id=?,revision=revision+1 WHERE mode='CHALLENGE'", newRule);
        var before = snapshot();
        assertThat(catchThrowableOfType(AppException.class,
                () -> submitAt(5, guest, game, openRequest, 1, "A")).getErrorCode()).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
        UUID request = UUID.randomUUID();
        var result = submitAt(5, guest, game, request, 1, "A");
        assertThat(result.correctOption()).isEqualTo("A");
        assertThat(result.explanation()).isEqualTo("Fixture explanation");
        assertThat(result.score()).isEqualTo(100);
        assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_sessions WHERE id=?", UUID.class, game)).isEqualTo(ruleId);
        before = snapshot();
        assertThat(catchThrowableOfType(AppException.class,
                () -> at(6, s -> s.open(guest, game, request, 1))).getErrorCode()).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(catchThrowableOfType(AppException.class,
                () -> submitAt(6, guest, game, request, 1, "D")).getErrorCode()).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(submitAt(6, guest, game, request, 1, "A")).isEqualTo(result);
        assertThat(at(6, s -> s.open(guest, game, openRequest, 1)).phase()).isEqualTo(GameSessionPhase.PRESENTING);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void exactTimedExpiryRejectsAndRollsBackLazyActivationRatherThanPersistingPartialAnswer() {
        UUID game = game(guest, true);
        at(0, s -> s.open(guest, game, UUID.randomUUID(), 1));
        var before = snapshot();
        var failure = catchThrowableOfType(AppException.class,
                () -> submitAt(40, guest, game, UUID.randomUUID(), 1, "A"));
        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED);
        assertThat(snapshot()).isEqualTo(before);
        var current = at(40, s -> s.current(guest, game));
        assertThat(current.answerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(current.expiresAt()).isEqualTo(NOW.plusSeconds(40));
        before = snapshot();
        assertThat(catchThrowableOfType(AppException.class,
                () -> submitAt(41, guest, game, UUID.randomUUID(), 1, "A")).getErrorCode()).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void untimedQuestionAcceptsMultiDayAnswerUsingServerTimeWithoutCreatingDeadlineOrInactivityLoss() {
        UUID game = game(guest, false);
        at(0, s -> s.open(guest, game, UUID.randomUUID(), 1));
        jdbc.update("UPDATE auth_sessions SET expires_at=? WHERE id=?",
                OffsetDateTime.ofInstant(NOW.plusSeconds(300000), ZoneOffset.UTC), guest.authSessionId());
        var result = submitAt(172800, guest, game, UUID.randomUUID(), 1, "A");
        assertThat(result.score()).isEqualTo(100);
        assertThat(result.answerStartedAt()).isEqualTo(NOW.plusSeconds(10));
        assertThat(result.answeredAt()).isEqualTo(NOW.plusSeconds(172800));
        assertThat(result.expiresAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT expires_at FROM game_answers WHERE session_id=?", OffsetDateTime.class, game)).isNull();
    }

    @Test void foreignOwnerAndRevokedFamilyCannotReplayAnExistingAnswer() {
        UUID game = game(guest, true); openAndStart(game, guest, 1, 0);
        UUID request = UUID.randomUUID(); submitAt(5, guest, game, request, 1, "A");
        var before = snapshot();
        assertThat(catchThrowableOfType(AppException.class,
                () -> submitAt(6, member, game, request, 1, "A")).getErrorCode()).isEqualTo(ErrorCode.GAME_SESSION_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
        jdbc.update("UPDATE auth_sessions SET revoked_at=? WHERE id=?", timestamp, guest.authSessionId());
        before = snapshot();
        assertThat(catchThrowableOfType(AppException.class,
                () -> submitAt(6, guest, game, request, 1, "A")).getErrorCode()).isEqualTo(ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void rejectedReceiptAfterFlushedAnswerAndTerminalReleaseRollsBackEverything() {
        UUID game = game(guest, true); openAndStart(game, guest, 1, 0);
        UUID request = UUID.randomUUID();
        var before = snapshot();
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT test_reject_answer_receipt CHECK(action<>'SUBMIT_ANSWER')");
        try {
            assertThatThrownBy(() -> submitAt(5, guest, game, request, 1, "B"))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT test_reject_answer_receipt"); }
        var retried = submitAt(5, guest, game, request, 1, "B");
        assertThat(retried.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
        assertThat(retried.phase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(retried.score()).isZero();
        assertThat(jdbc.queryForObject("SELECT active_player_id FROM game_sessions WHERE id=?", UUID.class, game)).isNull();
        assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND request_id=?",
                Integer.class, game, request)).isEqualTo(1);
        before = snapshot();
        assertThat(submitAt(6, guest, game, request, 1, "B")).isEqualTo(retried);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void samePlayerCanReuseCommandIdsInANewRunWhileReplayingOriginalTimedRunWithoutChangingEither() {
        UUID createRequest = UUID.randomUUID();
        UUID oldGame = creation.create(guest, createRequest, true);
        UUID open = UUID.randomUUID(); UUID start = UUID.randomUUID(); UUID answer = UUID.randomUUID();
        var oldOpen = at(0, s -> s.open(guest, oldGame, open, 1));
        var oldStart = at(1, s -> s.startAnswering(guest, oldGame, start, 1));
        var oldAnswer = submitAt(2, guest, oldGame, answer, 1, "A");
        openAndStart(oldGame, guest, 2, 3);
        submitAt(4, guest, oldGame, UUID.randomUUID(), 2, "B");
        UUID newGame = game(guest, false);
        var newOpen = at(10, s -> s.open(guest, newGame, open, 1));
        var newStart = at(11, s -> s.startAnswering(guest, newGame, start, 1));
        assertThat(newOpen.timerEnabled()).isFalse(); assertThat(oldOpen.timerEnabled()).isTrue();
        assertThat(newStart.expiresAt()).isNull();
        var before = snapshot();
        assertThat(creation.create(guest, createRequest, true)).isEqualTo(oldGame);
        assertThat(at(100, s -> s.open(guest, oldGame, open, 1))).isEqualTo(oldOpen);
        assertThat(at(100, s -> s.startAnswering(guest, oldGame, start, 1))).isEqualTo(oldStart);
        assertThat(submitAt(100, guest, oldGame, answer, 1, "A")).isEqualTo(oldAnswer);
        assertThat(snapshot()).isEqualTo(before);
        var active = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", newGame);
        assertThat(active.get("PHASE")).isEqualTo("QUESTION_ACTIVE");
        assertThat(active.get("ACTIVE_PLAYER_ID")).isEqualTo(guest.playerId());
        assertThat(active.get("SCORE")).isEqualTo(0L); assertThat(active.get("EXPIRES_AT")).isNull();
        var newAnswer = submitAt(101, guest, newGame, answer, 1, "B");
        assertThat(newAnswer.sessionId()).isEqualTo(newGame);
        assertThat(newAnswer.timerEnabled()).isFalse();
        assertThat(newAnswer.outcome()).isEqualTo(GameAnswerOutcome.WRONG);
        assertThat(newAnswer.score()).isZero();
        assertThat(oldAnswer.outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
        assertThat(oldAnswer.score()).isEqualTo(100L);
        before = snapshot();
        assertThat(at(102, s -> s.open(guest, newGame, open, 1))).isEqualTo(newOpen);
        assertThat(at(102, s -> s.startAnswering(guest, newGame, start, 1))).isEqualTo(newStart);
        assertThat(submitAt(102, guest, newGame, answer, 1, "B")).isEqualTo(newAnswer);
        assertThat(submitAt(102, guest, oldGame, answer, 1, "A")).isEqualTo(oldAnswer);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, oldGame)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, newGame)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id IN (?,?)", Integer.class, oldGame, newGame)).isEqualTo(3);
    }

    @Test void publicTransactionalBeanJoinsCallerTransactionAndRollbackRestoresSuccessfulFlushedAnswer() {
        UUID game = game(guest, false); openAndStart(game, guest, 1, 0);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var result = submission.submit(guest, game, UUID.randomUUID(), 1, "B");
            assertThat(result.phase()).isEqualTo(GameSessionPhase.FINISHED);
            assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("LOST");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
        var committed = submission.submit(guest, game, UUID.randomUUID(), 1, "A");
        assertThat(committed.score()).isEqualTo(100);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
    }

    private GameAnswerResponse resultAt(long seconds, UUID game, int number) {
        return new TransactionTemplate(transactions).execute(tx -> answerService(
                Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC)).result(guest, game, number));
    }

    @ParameterizedTest @CsvSource({"true,current", "false,current", "true,result", "false,result"})
    void successfulOwnedReloadCommitsInactivityButRejectedOpenAndReplayPreserveState(boolean timed, String route) {
        UUID game = game(guest, timed); openAndStart(game, guest, 1, 0);
        UUID request = UUID.randomUUID();
        var original = submitAt(5, guest, game, request, 1, "A");
        jdbc.update("UPDATE auth_sessions SET expires_at=? WHERE id=?", timestamp.plusSeconds(300000), guest.authSessionId());
        var before = snapshot();
        assertThat(submitAt(86405, guest, game, request, 1, "A")).isEqualTo(original);
        assertThat(snapshot()).isEqualTo(before); // Replaying a successful answer does not reconcile.
        assertThat(catchThrowableOfType(AppException.class,
                () -> at(86405, s -> s.open(guest, game, UUID.randomUUID(), 2))).getErrorCode())
                .isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(snapshot()).isEqualTo(before); // Error must roll back any provisional release.
        if (route.equals("current")) {
            assertThat(at(86405, s -> s.current(guest, game)).phase()).isEqualTo(GameSessionPhase.FINISHED);
        } else {
            assertThat(resultAt(86405, game, 1)).isEqualTo(original); // Original answer DTO remains immutable.
        }
        var saved = jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", game);
        assertThat(saved.get("RESULT")).isEqualTo("INACTIVITY");
        assertThat(saved.get("SCORE")).isEqualTo(100L); assertThat(saved.get("GUARANTEED_SCORE")).isEqualTo(100L);
        assertThat(saved.get("FINISHED_AT")).isEqualTo(timestamp.plusSeconds(86405));
        assertThat(saved.get("LAST_ANSWERED_AT")).isEqualTo(timestamp.plusSeconds(5));
        assertThat(saved.get("ACTIVE_PLAYER_ID")).isNull(); assertThat(saved.get("TIMER_ENABLED")).isEqualTo(timed);
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!table.equals("GAME_SESSIONS")) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
        assertThat(resultAt(86406, game, 1)).isEqualTo(original);
        assertThat(at(86406, s -> s.current(guest, game)).phase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(snapshot()).isEqualTo(after);
    }

    @Test void readingEarlierAnswerReconcilesCurrentTimeoutWithoutReplacingTheEarlierResult() {
        UUID game = game(guest, true); openAndStart(game, guest, 1, 0);
        var first = submitAt(5, guest, game, UUID.randomUUID(), 1, "A");
        openAndStart(game, guest, 2, 6);
        assertThat(resultAt(51, game, 1)).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("LOST");
        var timeout = resultAt(52, game, 2);
        assertThat(timeout.outcome()).isEqualTo(GameAnswerOutcome.TIMEOUT);
        assertThat(timeout.answeredAt()).isEqualTo(NOW.plusSeconds(51));
        assertThat(timeout.score()).isEqualTo(100); assertThat(timeout.selectedOption()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(2);
    }

    @Test void caughtRejectedCommandMarksCallerRollbackOnlyAndRestoresEvenFlushedTimeoutWrites() {
        UUID game = game(guest, true);
        jdbc.update("""
                UPDATE game_sessions SET created_at=?,phase='PRESENTING',current_question_number=1,
                    presented_at=?,presentation_expires_at=? WHERE id=?
                """, timestamp.minusSeconds(120), timestamp.minusSeconds(60), timestamp.minusSeconds(50), game);
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var failure = catchThrowableOfType(AppException.class,
                    () -> presentation.open(guest, game, UUID.randomUUID(), 1));
            assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
            games.flush();
            assertThat(jdbc.queryForObject("SELECT result FROM game_sessions WHERE id=?", String.class, game)).isEqualTo("LOST");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
        })).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(presentation.current(guest, game).phase()).isEqualTo(GameSessionPhase.FINISHED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
    }

    private record Attempt(GameAnswerResponse response, ErrorCode error) {}

    private Attempt attempt(UUID game, UUID request, String option) {
        try { return new Attempt(submitAt(5, guest, game, request, 1, option), null); }
        catch (AppException failure) { return new Attempt(null, failure.getErrorCode()); }
    }

    @ParameterizedTest @ValueSource(strings = {"identical", "changedPayload", "differentRequest"})
    void overlappingAnswersFinalizeOnceAndEitherReplayOrConflictAccordingToRequestPayload(String scenario) throws Exception {
        UUID game = game(guest, true); openAndStart(game, guest, 1, 0);
        UUID request = UUID.randomUUID();
        List<Attempt> outcomes = contend(guest.playerId(), List.of(
                () -> attempt(game, request, "A"),
                () -> attempt(game, scenario.equals("differentRequest") ? UUID.randomUUID() : request,
                        scenario.equals("changedPayload") ? "B" : "A")));
        var successful = outcomes.stream().filter(o -> o.response() != null).toList();
        if (scenario.equals("identical")) {
            assertThat(successful).hasSize(2);
            assertThat(successful.get(0).response()).isEqualTo(successful.get(1).response());
        } else {
            assertThat(successful).hasSize(1);
            assertThat(outcomes.stream().filter(o -> o.error() != null).map(Attempt::error).toList())
                    .containsExactly(scenario.equals("changedPayload") ? ErrorCode.REQUEST_ID_CONFLICT : ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var winner = successful.getFirst().response();
        var row = jdbc.queryForMap("SELECT * FROM game_answers WHERE session_id=?", game);
        assertThat(row.get("SELECTED_OPTION")).isEqualTo(winner.selectedOption());
        assertThat(row.get("SCORE")).isEqualTo(winner.score());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND action='SUBMIT_ANSWER'", Integer.class, game)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT score FROM game_sessions WHERE id=?", Long.class, game)).isEqualTo(winner.score());
        assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, game)).isEqualTo(winner.phase().name());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, game)).isEqualTo(1);
    }

    @Test void serverClockIsReadAgainAfterObservedGameLockWaitSoDeadlineCannotBeBypassed() throws Exception {
        UUID game = game(guest, true); openAndStart(game, guest, 1, 0);
        var before = snapshot();
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        var currentTime = new AtomicReference<>(NOW.plusSeconds(5));
        Clock clock = org.mockito.Mockito.mock(Clock.class);
        org.mockito.Mockito.when(clock.instant()).thenAnswer(call -> currentTime.get());
        try {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                games.lockCurrentByIdAndPlayerId(game, guest.playerId()).orElseThrow();
                locked.countDown(); waitFor(release);
            }));
            waitFor(locked);
            var contender = executor.submit(() -> catchThrowableOfType(AppException.class,
                    () -> new TransactionTemplate(transactions).executeWithoutResult(tx ->
                            answerService(clock).submit(guest, game, UUID.randomUUID(), 1, "A"))));
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            currentTime.set(NOW.plusSeconds(30)); release.countDown(); holder.get(5, TimeUnit.SECONDS);
            assertThat(contender.get(5, TimeUnit.SECONDS).getErrorCode()).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED);
            assertThat(snapshot()).isEqualTo(before);
        } finally {
            release.countDown(); executor.shutdownNow(); assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
}
