package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.FiftyFiftyResponse;
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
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
import com.whoisthegambleking.backend.mapper.AudienceMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Same guarded offline H2 context: transaction wiring, frozen content, atomic rollback and lifecycle parity. */
class AudienceIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PhoneFriendService phoneService;
    @Autowired private ExpertPanelService expertService;
    @Autowired private AudienceService audience;
    @Autowired private AudienceMapper mapper;
    @Autowired private FiftyFiftyMapper fiftyMapper;
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository uses;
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
    private PlayerPrincipal other;
    private UUID rule;
    private UUID gameId;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();
    private final UUID request = new UUID(0, 2);

    private PlayerPrincipal actor(boolean linked) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player(linked ? "Audience member" : "Audience guest", AvatarCode.AVATAR_01, NOW);
            Account account = null;
            if (linked) {
                account = new Account("audience-service@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
                entities.persist(account); player.linkAccount(account, NOW);
            }
            entities.persist(player);
            var kind = linked ? PrincipalType.ACCOUNT : PrincipalType.GUEST;
            var family = new AuthSession(player, kind, NOW, NOW.plusSeconds(300000));
            entities.persist(family);
            return new PlayerPrincipal(player.getId(), kind, account == null ? null : account.getId(), family.getId(),
                    linked ? AccountRole.PLAYER : null);
        });
    }

    @BeforeEach void fixtures() {
        principal = actor(true); other = actor(false);
        rule = versions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, true), new GameRuleRequest.Level(300L, false)),
                10, 120, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F33_4_SERVICE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F33_4_SERVICE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F33_4_SERVICE_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = version(question, 1, number, "B");
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "audience_service_" + number));
        }
    }

    private UUID version(long question, int revision, int number, String correct) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth',?,'Hidden explanation',?,?,?)
                """, id, question, revision, number, category, subcategory, correct,
                "audience_service_" + number, "a".repeat(64), NOW.atOffset(ZoneOffset.UTC));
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

    private void game(boolean timed, boolean answering) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = new GameSession(entities.getReference(Player.class, principal.playerId()),
                    entities.getReference(GameRuleSet.class, rule), timed, new UUID(0, 1), selected, NOW);
            gameId = game.getId(); games.insert(game);
            game.present(1, NOW, NOW.plusSeconds(10));
            if (answering) game.startAnswering(NOW, timed ? NOW.plusSeconds(30) : null);
            games.flush();
        });
    }

    private Clock clock(long seconds) {
        return Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC);
    }

    private AudienceService serviceAt(long seconds) {
        // Smallest allowed shares: A24/B26/C25/D25 before help, B51/C49 after help.
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { return 0; }
            @Override public int nextInt(int origin, int bound) { return origin; }
        };
        return new AudienceService(identities, families, credentials, games, commands, uses, fifties,
                new AudienceDistributionService(random), new AudienceProjectionService(), mapper, reconciliation, clock(seconds));
    }

    private AudienceResponse at(long seconds, Function<AudienceService, AudienceResponse> action) {
        return new TransactionTemplate(transactions).execute(tx -> action.apply(serviceAt(seconds)));
    }

    private FiftyFiftyResponse fifty(long seconds, UUID requestId, int number) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { return 0; }
            @Override public int nextInt(int bound) { return 1; }
        };
        return new TransactionTemplate(transactions).execute(tx -> new FiftyFiftyService(identities, families,
                credentials, games, commands, fifties, uses, new FiftyFiftySelectionService(random), fiftyMapper,
                reconciliation, clock(seconds)).use(principal, gameId, requestId, number));
    }

    private GameAnswerResponse answer(long seconds, UUID requestId, int number, String option) {
        return new TransactionTemplate(transactions).execute(tx -> new GameAnswerService(identities, families,
                credentials, games, commands, answers, fifties, uses, scoring, answerMapper, reconciliation,
                clock(seconds)).submit(principal, gameId, requestId, number, option));
    }

    private GamePresentationService presentation(long seconds) {
        return new GamePresentationService(identities, families, credentials, games, commands, fifties, audience, phoneService, expertService, presentationMapper,
                reconciliation, clock(seconds));
    }

    private void nextQuestion(long seconds) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            presentation(seconds).open(principal, gameId, new UUID(0, 20), 2);
            presentation(seconds + 1).startAnswering(principal, gameId, new UUID(0, 21), 2);
        });
    }

    private void error(Runnable action, ErrorCode expected) {
        var error = catchThrowableOfType(AppException.class, action::run);
        assertThat(error).isNotNull(); assertThat(error.getErrorCode()).isEqualTo(expected);
    }

    private void assertProjected(AudienceResponse result) {
        assertThat(result.percentages()).isEqualTo(Map.of("A", 0, "B", 51, "C", 49, "D", 0));
        assertThat(result.eliminatedOptions()).containsExactly("A", "D");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void springTransactionalUseCommitsSafeResultAndReloadReplayPreserveOriginalRows(boolean timed) {
        game(timed, true);
        // Exercise the actual proxied bean; assert outcome invariants, never a random frequency or exact draw.
        var result = audience.use(principal, gameId, request, 1);
        assertThat(result.eliminatedOptions()).isEmpty();
        assertThat(result.percentages()).containsOnlyKeys("A", "B", "C", "D");
        assertThat(result.percentages().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
        assertThat(result.percentages().get("B")).isGreaterThan(result.percentages().get("A"))
                .isGreaterThan(result.percentages().get("C")).isGreaterThan(result.percentages().get("D"));
        assertThat(result.questionVersionId()).isEqualTo(selected.getFirst().versionId());
        assertThat(result.usedAt()).isEqualTo(NOW);
        assertThat(result.timerEnabled()).isEqualTo(timed);
        assertThat(json.writeValueAsString(result)).doesNotContain("correctOption", "correctAnswer", "explanation", "Hidden", "fiftyFiftyId", "audienceId");
        var before = snapshot();
        assertThat(at(5, service -> service.use(principal, gameId, request, 1))).isEqualTo(result);
        assertThat(at(5, service -> service.current(principal, gameId))).isEqualTo(result);
        assertThat(snapshot()).isEqualTo(before);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(game.getPhase()).isEqualTo(GameSessionPhase.QUESTION_ACTIVE);
            assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(30) : null);
            var use = uses.findBySessionIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(use.getId().version()).isEqualTo(7);
            assertThat(use.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        });
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void duePresentationActivationCommitsSavedWindowInEitherTimingOption(boolean timed) {
        game(timed, false);
        var result = at(10, service -> service.use(principal, gameId, request, 1));
        assertThat(result.usedAt()).isEqualTo(NOW.plusSeconds(10));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(game.getAnswerStartedAt()).isEqualTo(NOW.plusSeconds(10));
            assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(40) : null);
        });
    }

    @Test void expiredLazyUseRollsBackActivationWithoutConsumingHelpOrInventingTimeout() {
        game(true, false); var before = snapshot();
        error(() -> at(40, service -> service.use(principal, gameId, request, 1)), ErrorCode.GAME_ANSWER_EXPIRED);
        assertThat(snapshot()).isEqualTo(before);
        // A later successful read performs lifecycle reconciliation, even when no outcome exists.
        assertThat(at(40, service -> service.current(principal, gameId))).isNull();
        assertThat(jdbc.queryForObject("SELECT outcome FROM game_answers WHERE session_id=?", String.class, gameId)).isEqualTo("TIMEOUT");
    }

    @Test void lateReceiptFailureRollsBackAlreadyFlushedOutcomeAndLazyActivation() {
        game(true, false);
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT test_reject_audience_receipt CHECK (action <> 'ASK_AUDIENCE')");
        try {
            var before = snapshot();
            assertThatThrownBy(() -> at(10, service -> service.use(principal, gameId, request, 1)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT test_reject_audience_receipt"); }
        assertThat(at(10, service -> service.use(principal, gameId, request, 1)).percentages()).hasSize(4);
    }

    @Test void outerCallerRollbackPreservesAllTablesAfterSuccessfulProxiedUse() {
        game(false, true); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(audience.use(principal, gameId, request, 1).percentages()).hasSize(4);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void updatedDisabledCatalogCannotReplaceSavedQuestionVersionOrCorrectLabel() {
        game(true, true);
        long question = selected.getFirst().questionId();
        version(question, 2, 1, "A");
        jdbc.update("UPDATE questions SET current_version=2,status='DISABLED',revision=revision+1 WHERE id=?", question);
        var result = at(1, service -> service.use(principal, gameId, request, 1));
        assertThat(result.questionVersionId()).isEqualTo(selected.getFirst().versionId());
        assertThat(result.percentages().get("B")).isEqualTo(26);
        fifty(2, new UUID(0, 3), 1);
        assertProjected(at(3, service -> service.current(principal, gameId)));
        assertThat(answer(4, new UUID(0, 4), 1, "B").outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void longReloadReconcilesTimedTimeoutButKeepsUntimedActiveAndOriginalOutcome(boolean timed) {
        game(timed, true);
        var result = at(1, service -> service.use(principal, gameId, request, 1));
        fifty(2, new UUID(0, 9), 1);
        var useRows = jdbc.queryForList("SELECT * FROM game_audience_uses WHERE session_id=?", gameId);
        var commandRows = jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId);
        assertProjected(at(172800, service -> service.current(principal, gameId)));
        assertThat(jdbc.queryForObject("SELECT phase FROM game_sessions WHERE id=?", String.class, gameId))
                .isEqualTo(timed ? "FINISHED" : "QUESTION_ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, gameId)).isEqualTo(timed ? 1 : 0);
        if (!timed) assertThat(jdbc.queryForObject("SELECT expires_at FROM game_sessions WHERE id=?", Instant.class, gameId)).isNull();
        var afterReload = snapshot();
        assertThat(at(172801, service -> service.use(principal, gameId, request, 1))).isEqualTo(result);
        assertThat(snapshot()).isEqualTo(afterReload);
        assertThat(jdbc.queryForList("SELECT * FROM game_audience_uses WHERE session_id=?", gameId)).isEqualTo(useRows);
        assertThat(jdbc.queryForList("SELECT * FROM game_presentation_commands WHERE session_id=?", gameId)).isEqualTo(commandRows);
        if (!timed) assertThat(answer(172802, new UUID(0, 3), 1, "B").outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
    }

    @Test void sharedRequestNamespaceConflictsInBothDirectionsWithoutWrites() {
        game(true, true);
        fifty(0, request, 1);
        var before = snapshot();
        error(() -> at(1, service -> service.use(principal, gameId, request, 1)), ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
        UUID helpRequest = new UUID(0, 3);
        at(1, service -> service.use(principal, gameId, helpRequest, 1));
        var used = snapshot();
        error(() -> fifty(2, helpRequest, 1), ErrorCode.REQUEST_ID_CONFLICT);
        error(() -> at(2, service -> service.use(principal, gameId, helpRequest, 2)), ErrorCode.REQUEST_ID_CONFLICT);
        error(() -> at(2, service -> service.use(principal, gameId, new UUID(0, 4), 1)), ErrorCode.GAME_LIFELINE_ALREADY_USED);
        error(() -> answer(2, helpRequest, 1, "B"), ErrorCode.REQUEST_ID_CONFLICT);
        error(() -> new TransactionTemplate(transactions).execute(tx -> presentation(2).open(principal, gameId, helpRequest, 1)),
                ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(snapshot()).isEqualTo(used);
    }

    @Test void persistedFamilyRevocationDeniesBothReplayAndReloadWithoutWrites() {
        game(false, true); at(1, service -> service.use(principal, gameId, request, 1));
        jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", principal.authSessionId());
        var before = snapshot();
        error(() -> at(2, service -> service.use(principal, gameId, request, 1)), ErrorCode.UNAUTHENTICATED);
        error(() -> at(2, service -> service.current(principal, gameId)), ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void foreignGuestCannotReadOrReplayMemberOutcome() {
        game(true, true); at(1, service -> service.use(principal, gameId, request, 1));
        var before = snapshot();
        error(() -> at(2, service -> service.use(other, gameId, request, 1)), ErrorCode.GAME_SESSION_NOT_FOUND);
        error(() -> at(2, service -> service.current(other, gameId)), ErrorCode.GAME_SESSION_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void eligibleGuestCanUseAndReloadItsOwnPersistedOutcome() {
        principal = other;
        game(false, true);
        var result = audience.use(principal, gameId, request, 1);
        assertThat(result.percentages()).hasSize(4);
        assertThat(audience.current(principal, gameId)).isEqualTo(result);
        assertThat(result.timerEnabled()).isFalse();
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void eitherLifelineOrderProjectsCurrentWhileReplayingImmutableOriginal(boolean timed, boolean audienceFirst) {
        game(timed, true);
        var original = audienceFirst ? at(2, service -> service.use(principal, gameId, request, 1)) : null;
        UUID fiftyRequest = new UUID(0, 3);
        var eliminated = fifty(audienceFirst ? 3 : 2, fiftyRequest, 1);
        if (!audienceFirst) original = at(3, service -> service.use(principal, gameId, request, 1));
        assertThat(eliminated.eliminatedOptions()).containsExactly("A", "D");
        assertThat(original.percentages()).isEqualTo(audienceFirst
                ? Map.of("A", 24, "B", 26, "C", 25, "D", 25) : Map.of("A", 0, "B", 51, "C", 49, "D", 0));
        assertThat(original.eliminatedOptions()).isEqualTo(audienceFirst ? List.of() : List.of("A", "D"));
        var before = snapshot();
        var current = at(4, service -> service.current(principal, gameId));
        assertProjected(current);
        assertThat(current.usedAt()).isEqualTo(original.usedAt());
        assertThat(at(100, service -> service.use(principal, gameId, request, 1))).isEqualTo(original);
        assertThat(fifty(100, fiftyRequest, 1)).isEqualTo(eliminated);
        assertThat(snapshot()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM game_sessions WHERE id=?", Instant.class, gameId))
                .isEqualTo(timed ? NOW.plusSeconds(30) : null);
    }

    @Test void fiftyOnPreviousQuestionDoesNotEliminateAudienceOptionsOnNextQuestion() {
        game(false, true);
        fifty(1, new UUID(0, 3), 1);
        answer(2, new UUID(0, 4), 1, "B");
        nextQuestion(3);
        var original = at(5, service -> service.use(principal, gameId, request, 2));
        assertThat(original.questionNumber()).isEqualTo(2);
        assertThat(original.eliminatedOptions()).isEmpty();
        assertThat(original.percentages()).isEqualTo(Map.of("A", 24, "B", 26, "C", 25, "D", 25));
        assertThat(at(6, service -> service.current(principal, gameId))).isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT fifty_fifty_id FROM game_audience_uses WHERE session_id=?", UUID.class, gameId)).isNull();
    }

    @Test void fiftyOnLaterQuestionCannotProjectOriginalAudiencePoll() {
        game(false, true);
        var original = at(1, service -> service.use(principal, gameId, request, 1));
        answer(2, new UUID(0, 4), 1, "B");
        nextQuestion(3);
        fifty(5, new UUID(0, 3), 2);
        var before = snapshot();
        assertThat(at(6, service -> service.current(principal, gameId))).isEqualTo(original);
        assertThat(at(6, service -> service.use(principal, gameId, request, 1))).isEqualTo(original);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void newCommandsCannotPrecedePersistedAudienceTimeButOriginalReplayStaysAvailable() {
        game(true, true);
        var original = at(5, service -> service.use(principal, gameId, request, 1));
        var before = snapshot();
        error(() -> fifty(4, new UUID(0, 3), 1), ErrorCode.INTERNAL_ERROR);
        error(() -> answer(4, new UUID(0, 4), 1, "B"), ErrorCode.INTERNAL_ERROR);
        error(() -> at(4, service -> service.current(principal, gameId)), ErrorCode.INTERNAL_ERROR);
        assertThat(at(4, service -> service.use(principal, gameId, request, 1))).isEqualTo(original);
        assertThat(snapshot()).isEqualTo(before);
        fifty(6, new UUID(0, 3), 1);
        assertThat(answer(7, new UUID(0, 4), 1, "B").outcome()).isEqualTo(GameAnswerOutcome.CORRECT);
    }
}
