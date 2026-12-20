package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.PhoneFriendResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.mapper.PhoneFriendMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePhoneFriendUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Same guarded offline H2 context: transaction wiring, frozen content, atomic rollback and lifecycle parity. */
class PhoneFriendIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private PhoneFriendService phone;
    @Autowired private PhoneFriendMapper mapper;
    @Autowired private com.whoisthegambleking.backend.mapper.FiftyFiftyMapper fiftyMapper;
    @Autowired private GameSessionRepository games;
    @Autowired private GamePhoneFriendUseRepository uses;
    @Autowired private GamePresentationCommandRepository commands;
    @Autowired private GameFiftyFiftyUseRepository fifties;
    @Autowired private GameAnswerRepository answers;
    @Autowired private CurrentIdentityService identities;
    @Autowired private AuthSessionRepository families;
    @Autowired private RefreshTokenRepository credentials;
    @Autowired private GameReconciliationService reconciliation;
    @Autowired private GameScoringService scoring;
    @Autowired private GameAnswerMapper answerMapper;
    @Autowired private GameRuleVersionService versions;
    @Autowired private AdvisorRepository advisors;
    @Autowired private AdvisorResponseRepository responses;
    @Autowired private GameAudienceUseRepository audienceUses;
    private UUID advisor;
    private UUID reviewer;
    private final List<UUID> contentIds = new ArrayList<>();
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
                account = new Account("phone-service@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F34_3_SERVICE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F34_3_SERVICE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F34_3_SERVICE_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = version(question, 1, number, "B");
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "phone_service_" + number));
        }
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var admin = new Account("phone-review@example.test", "hash", AccountRole.ADMIN, NOW);
            var character = new Advisor("Phone advisor", NOW);
            entities.persist(admin); entities.persist(character);
            advisor = character.getId(); reviewer = admin.getId();
            for (var question : selected) for (String option : List.of("A", "B", "C", "D")) {
                var content = new AdvisorResponse(character, entities.getReference(QuestionVersion.class, question.versionId()),
                        AdvisorResponseRole.PHONE_A_FRIEND, option, "Approved suggestion " + option, NOW);
                content.approve(admin, NOW); entities.persist(content); contentIds.add(content.getId());
            }
        });
    }

    private UUID version(long question, int revision, int number, String correct) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth',?,'Hidden explanation',?,?,?)
                """, id, question, revision, number, category, subcategory, correct,
                "phone_service_" + number, "a".repeat(64), NOW.atOffset(ZoneOffset.UTC));
        return id;
    }

    @AfterEach void removeOwnedFixtures() {
        if (gameId != null) {
            jdbc.update("DELETE FROM game_presentation_commands WHERE session_id=?", gameId);
            jdbc.update("DELETE FROM game_phone_friend_uses WHERE session_id=?", gameId);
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
        for (UUID id : contentIds) jdbc.update("DELETE FROM advisor_responses WHERE id=?", id);
        if (advisor != null) jdbc.update("DELETE FROM advisors WHERE id=?", advisor);
        if (reviewer != null) jdbc.update("DELETE FROM accounts WHERE id=?", reviewer);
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

    private Clock clock(long seconds) { return Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC); }

    private PhoneFriendService serviceAt(long seconds, boolean correct) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { return 0; }
            @Override public int nextInt(int bound) { return bound == 100 && !correct ? 99 : 0; }
        };
        return new PhoneFriendService(identities, families, credentials, games, commands, uses, fifties,
                advisors, responses, new PhoneFriendSelectionService(random), mapper, reconciliation, clock(seconds));
    }

    private PhoneFriendResponse use(long seconds, boolean correct, UUID requestId) {
        return new TransactionTemplate(transactions).execute(tx -> serviceAt(seconds, correct).use(principal, gameId, requestId, 1));
    }

    private GameAnswerService answerAt(long seconds) {
        return new GameAnswerService(identities, families, credentials, games, commands, answers, fifties,
                audienceUses, scoring, answerMapper, reconciliation, clock(seconds));
    }

    private void error(Runnable work, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, work::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void proxiedFirstUseCommitsAndReloadReplayNeverExtendsAgain(boolean timed) {
        game(timed, true);
        var result = phone.use(principal, gameId, request, 1);
        assertThat(result.suggestedOption()).isIn("A", "B", "C", "D");
        assertThat(result.contentText()).isEqualTo("Approved suggestion " + result.suggestedOption());
        assertThat(result.questionVersionId()).isEqualTo(selected.getFirst().versionId());
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
        assertThat(result.usedAt()).isEqualTo(NOW);
        assertThat(json.writeValueAsString(result)).doesNotContain("correctOption", "correctAnswer", "explanation", "Hidden", "password", "audioUrl");
        var before = snapshot();
        assertThat(use(5, false, request)).isEqualTo(result);
        assertThat(snapshot()).isEqualTo(before);
        error(() -> use(5, true, new UUID(0, 3)), ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void finalReceiptFailureRollsBackFlushedOutcomeAndThirtySecondExtension(boolean timed) {
        game(timed, true); var before = snapshot();
        jdbc.execute("ALTER TABLE game_presentation_commands ADD CONSTRAINT ck_phone_test_failure CHECK (action <> 'PHONE_A_FRIEND')");
        try {
            assertThatThrownBy(() -> use(5, true, request)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_presentation_commands DROP CONSTRAINT ck_phone_test_failure"); }
        var result = use(5, true, request);
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
    }

    @Test void missingApprovedExactVersionContentRollsBackWithoutConsuming() {
        game(true, true);
        jdbc.update("UPDATE advisor_responses SET status='DISABLED' WHERE question_version_id=?", selected.getFirst().versionId());
        var before = snapshot();
        error(() -> use(5, true, request), ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
        assertThat(snapshot()).isEqualTo(before);
        // Suitable content for another saved version cannot be substituted.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM advisor_responses WHERE status='APPROVED'", Integer.class)).isEqualTo(4);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void duePresentationActivationAndCallerRollbackAreAtomic(boolean timed) {
        game(timed, false); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var result = serviceAt(10, true).use(principal, gameId, request, 1);
            assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(70) : null);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
        var result = use(10, true, request);
        assertThat(result.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(70) : null);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void answerAfterOriginalDeadlineAndLifecycleRespectSavedExtension(boolean timed) {
        game(timed, true); use(5, true, request);
        reconciliation.reconcile(principal.playerId(), gameId);
        var result = new TransactionTemplate(transactions).execute(tx ->
                answerAt(35).submit(principal, gameId, new UUID(0, 3), 1, "B"));
        assertThat(result).isNotNull();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.findByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            assertThat(game.getPhase()).isEqualTo(GameSessionPhase.BETWEEN_QUESTIONS);
            assertThat(game.getScore()).isEqualTo(100);
            assertThat(game.getExpiresAt()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
        });
    }

    @Test void timedReconciliationUsesNewExactDeadlineAndReplaySurvivesTimeout() {
        game(true, true); var receipt = use(5, true, request);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> reconciliation.reconcileLocked(
                games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow(), NOW.plusSeconds(35)));
        assertThat(snapshot()).isEqualTo(before);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> reconciliation.reconcileLocked(
                games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow(), NOW.plusSeconds(60)));
        assertThat(jdbc.queryForObject("SELECT outcome FROM game_answers WHERE session_id=?", String.class, gameId)).isEqualTo("TIMEOUT");
        assertThat(use(61, false, request)).isEqualTo(receipt);
    }

    @Test void fiftyFiftyBeforePhoneRestrictsWrongSuggestionWithoutChangingReplay() {
        game(true, true);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var game = games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            var fifty = new com.whoisthegambleking.backend.entity.GameFiftyFiftyUse(game,
                    selected.getFirst().versionId(), List.of("A", "D"), NOW.plusSeconds(2));
            fifties.insert(fifty); games.flush();
            commands.insert(com.whoisthegambleking.backend.entity.GamePresentationCommand.fiftyFifty(game, new UUID(0, 4), fifty));
        });
        var result = use(5, false, request);
        assertThat(result.suggestedOption()).isEqualTo("C");
        assertThat(result.contentText()).isEqualTo("Approved suggestion C");
        assertThat(use(6, true, request)).isEqualTo(result);
    }

    @Test void laterDisableAndQuestionAdvanceDoNotChangeOriginalReplay() {
        game(false, true); var result = use(5, false, request);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            entities.find(AdvisorResponse.class, result.responseId()).disable(NOW.plusSeconds(6));
            entities.find(Advisor.class, advisor).changeEnabled(false, NOW.plusSeconds(6));
            answerAt(7).submit(principal, gameId, new UUID(0, 3), 1, "B");
            var game = games.findByIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            game.present(2, NOW.plusSeconds(8), NOW.plusSeconds(18));
            game.startAnswering(NOW.plusSeconds(9), null);
        });
        var before = snapshot();
        assertThat(use(10, true, request)).isEqualTo(result);
        assertThat(snapshot()).isEqualTo(before);
        error(() -> new TransactionTemplate(transactions).execute(tx -> serviceAt(10, true).use(principal, gameId, new UUID(0, 5), 2)),
                ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void foreignOwnerAndRevokedFamilyCannotReplaySuccessfulReceipt() {
        game(true, true); use(5, true, request); var before = snapshot();
        error(() -> new TransactionTemplate(transactions).execute(tx -> serviceAt(6, true).use(other, gameId, request, 1)),
                ErrorCode.GAME_SESSION_NOT_FOUND);
        assertThat(snapshot()).isEqualTo(before);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> entities.find(AuthSession.class, principal.authSessionId()).revoke(NOW.plusSeconds(6)));
        before = snapshot();
        error(() -> use(7, true, request), ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void expiredFirstUseCannotRescueQuestionAndLeavesNoOutcomeOrExtension() {
        game(true, true); var before = snapshot();
        error(() -> use(30, true, request), ErrorCode.GAME_ANSWER_EXPIRED);
        assertThat(snapshot()).isEqualTo(before);
    }
    @Test void phoneBeforeFiftyFiftyKeepsOriginalWrongSuggestionEvenIfLaterRemoved() {
        game(true, true); var result = use(5, false, request);
        assertThat(result.suggestedOption()).isEqualTo("A");
        RandomGenerator retainD = new RandomGenerator() {
            @Override public long nextLong() { return 0; }
            @Override public int nextInt(int bound) { return 2; }
        };
        var fifty = new TransactionTemplate(transactions).execute(tx ->
                new FiftyFiftyService(identities, families, credentials, games, commands, fifties, audienceUses,
                        new FiftyFiftySelectionService(retainD), fiftyMapper, reconciliation, clock(6))
                        .use(principal, gameId, new UUID(0, 4), 1));
        assertThat(fifty.eliminatedOptions()).containsExactly("A", "C");
        assertThat(use(7, true, request)).isEqualTo(result);
        var before = snapshot();
        error(() -> new TransactionTemplate(transactions).execute(tx ->
                answerAt(8).submit(principal, gameId, new UUID(0, 5), 1, "A")), ErrorCode.GAME_OPTION_ELIMINATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void untimedLifecyclePreservesNoDeadlineAndOriginalReceiptAfterLongIdle() {
        game(false, true); var result = use(5, true, request); var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> reconciliation.reconcileLocked(
                games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow(), NOW.plusSeconds(172800)));
        assertThat(snapshot()).isEqualTo(before);
        assertThat(use(172800, false, request)).isEqualTo(result);
        assertThat(result.expiresAt()).isNull();
    }

    @Test void backwardAnswerClockCannotPrecedePhoneUseAndRollsBackWithoutChanges() {
        game(true, true); use(5, true, request); var before = snapshot();
        error(() -> new TransactionTemplate(transactions).execute(tx ->
                answerAt(4).submit(principal, gameId, new UUID(0, 3), 1, "B")), ErrorCode.INTERNAL_ERROR);
        assertThat(snapshot()).isEqualTo(before);
    }

}
