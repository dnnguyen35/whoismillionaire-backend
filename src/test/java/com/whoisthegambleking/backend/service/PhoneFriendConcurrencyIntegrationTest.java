package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import com.whoisthegambleking.backend.dto.response.AudioPresignedRequestResponse;
import com.whoisthegambleking.backend.dto.response.FiftyFiftyResponse;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.dto.response.PhoneFriendResponse;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import com.whoisthegambleking.backend.entity.AudioPublication;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import com.whoisthegambleking.backend.mapper.AudienceMapper;
import com.whoisthegambleking.backend.mapper.AudioUploadTicketMapper;
import com.whoisthegambleking.backend.mapper.FiftyFiftyMapper;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.mapper.PhoneFriendMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AudioAssetLocationRepository;
import com.whoisthegambleking.backend.repository.AudioAssetRepository;
import com.whoisthegambleking.backend.repository.AudioPublicationRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GamePhoneFriendUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AudioAdministrationSupport;
import com.whoisthegambleking.backend.support.AudioStorageFixtures;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Bounded observed H2 lock waits with committed state/rollback evidence; no PostgreSQL inference. */
class PhoneFriendConcurrencyIntegrationTest extends AudioAdministrationSupport {
    @Autowired private PhoneFriendService phoneService;
    @Autowired private ExpertPanelService expertService;
    @Autowired private AudienceService audienceService;
    @Autowired private FiftyFiftyMapper fiftyMapper;
    @Autowired private AudienceMapper audienceMapper;
    @Autowired private GameSessionRepository games;
    @Autowired private GameAudienceUseRepository audiences;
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
    @Autowired private PhoneFriendMapper phoneMapper;
    @Autowired private GamePhoneFriendUseRepository uses;
    @Autowired private AdvisorRepository advisors;
    @Autowired private AdvisorResponseRepository responses;
    @Autowired private AudioPublicationRepository publications;
    @Autowired private AudioAssetRepository assets;
    @Autowired private AudioAssetLocationRepository locations;
    @Autowired private AudioUploadTicketMapper signingMapper;
    @Autowired private ObjectProvider<R2AudioStorage> storage;
    @Autowired private GameLifecycleBatchService batches;
    private UUID advisorId;
    private UUID reviewerId;
    private UUID policyId;
    private final List<UUID> responseIds = new ArrayList<>();
    private final List<UUID> assetIds = new ArrayList<>();
    private PlayerPrincipal principal;
    private UUID rule;
    private UUID gameId;
    private long category;
    private long subcategory;
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();

    private PlayerPrincipal actor() {
        return new TransactionTemplate(transactions).execute(tx -> {
            var player = new Player("Phone member", AvatarCode.AVATAR_01, NOW);
            var account = new Account("phone-concurrency@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F34_5_CONCURRENT')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F34_5_CONCURRENT'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'FIXTURE')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (int number = 1; number <= 2; number++) {
            String source = "F34_5_CONCURRENT_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC));
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            UUID version = version(question, 1, number, "B");
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "phone_concurrent_" + number));
        }
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var admin = new Account("phone-concurrent-review@example.test", "hash", AccountRole.ADMIN, NOW);
            var advisor = new Advisor("Phone advisor", NOW);
            entities.persist(admin); entities.persist(advisor);
            reviewerId = admin.getId(); advisorId = advisor.getId();
            var policy = new AudioUploadPolicy(20971520, admin, NOW);
            entities.persist(policy); policyId = policy.getId();
            for (var question : selected) for (String option : List.of("A", "B", "C", "D")) {
                var response = new AdvisorResponse(advisor, entities.getReference(QuestionVersion.class, question.versionId()),
                        AdvisorResponseRole.PHONE_A_FRIEND, option, "Approved advice " + option, NOW);
                response.approve(admin, NOW); entities.persist(response); responseIds.add(response.getId());
                var asset = new AudioAsset(response, policy, 1024, 20971520, 1000, "a".repeat(64), admin, NOW);
                asset.approve(admin, NOW); entities.persist(asset); assetIds.add(asset.getId());
                entities.persist(new AudioAssetLocation(asset, AudioStorageFixtures.ENDPOINT, AudioStorageFixtures.BUCKET));
                var publication = new AudioPublication(response, admin, NOW); publication.publish(asset, admin, NOW);
                entities.persist(publication);
            }
        });
        when(audioStorage.presignPlayback(any(), any())).thenAnswer(call -> new R2AudioStorage.SignedRequest(
                URI.create("https://audio.example.invalid/?signature=public-fixture"), Map.of(), call.getArgument(1)));
    }

    private UUID version(long question, int revision, int number, String correct) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,1,?,?,?,'VN','Saved question','First','Second','Third','Fourth',?,'Hidden explanation',?,?,?)
                """, id, question, revision, number, category, subcategory, correct,
                "phone_concurrent_" + number, "a".repeat(64), NOW.atOffset(ZoneOffset.UTC));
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
        for (UUID id : responseIds) jdbc.update("DELETE FROM audio_publications WHERE id=?", id);
        for (UUID id : assetIds) {
            jdbc.update("DELETE FROM audio_asset_locations WHERE id=?", id);
            jdbc.update("DELETE FROM audio_assets WHERE id=?", id);
        }
        for (UUID id : responseIds) jdbc.update("DELETE FROM advisor_responses WHERE id=?", id);
        if (policyId != null) jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", policyId);
        if (advisorId != null) jdbc.update("DELETE FROM advisors WHERE id=?", advisorId);
        if (reviewerId != null) jdbc.update("DELETE FROM accounts WHERE id=?", reviewerId);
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
    private final AtomicInteger phoneDraws = new AtomicInteger();
    private final AtomicInteger polls = new AtomicInteger();
    private final AtomicInteger fiftyDraws = new AtomicInteger();

    private Clock clock(long seconds) { return Clock.fixed(NOW.plusSeconds(seconds), ZoneOffset.UTC); }

    private PhoneFriendService phoneService(Clock clock, boolean correct) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected draw"); }
            @Override public int nextInt(int bound) {
                if (bound == 100) { phoneDraws.incrementAndGet(); return correct ? 0 : 99; }
                assertThat(bound).isEqualTo(3); return 0;
            }
        };
        return new PhoneFriendService(identities, families, credentials, games, commands, uses, fifties,
                advisors, responses, new PhoneFriendSelectionService(random), phoneMapper, reconciliation, clock);
    }

    private PhoneFriendResponse phone(long seconds, UUID request, boolean correct) {
        return new TransactionTemplate(transactions).execute(tx -> phoneService(clock(seconds), correct).use(principal, gameId, request, 1));
    }

    private AudienceResponse audience(long seconds, UUID request) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected draw"); }
            @Override public int nextInt(int origin, int bound) { if (bound == 101) polls.incrementAndGet(); return origin; }
        };
        return new TransactionTemplate(transactions).execute(tx -> new AudienceService(identities, families, credentials,
                games, commands, audiences, fifties, new AudienceDistributionService(random), new AudienceProjectionService(),
                audienceMapper, reconciliation, clock(seconds)).use(principal, gameId, request, 1));
    }

    private FiftyFiftyResponse fifty(long seconds, UUID request) {
        RandomGenerator random = new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected draw"); }
            @Override public int nextInt(int bound) { assertThat(bound).isEqualTo(3); fiftyDraws.incrementAndGet(); return 1; }
        };
        return new TransactionTemplate(transactions).execute(tx -> new FiftyFiftyService(identities, families,
                credentials, games, commands, fifties, audiences, new FiftyFiftySelectionService(random),
                fiftyMapper, reconciliation, clock(seconds)).use(principal, gameId, request, 1));
    }

    private GameAnswerResponse answer(long seconds, UUID request, String option) {
        return new TransactionTemplate(transactions).execute(tx -> new GameAnswerService(identities, families, credentials,
                games, commands, answers, fifties, audiences, scoring, answerMapper, reconciliation, clock(seconds))
                .submit(principal, gameId, request, 1, option));
    }

    private GamePresentationResponse current(long seconds) {
        return new TransactionTemplate(transactions).execute(tx -> new GamePresentationService(identities, families,
                credentials, games, commands, fifties, audienceService, phoneService, expertService, presentationMapper, reconciliation, clock(seconds))
                .current(principal, gameId));
    }

    private PhoneFriendAudioService audioService(Clock clock) {
        return new PhoneFriendAudioService(phoneService(clock, true), advisors, responses, publications, assets, locations,
                storage, signingMapper, audioProperties, clock);
    }

    @Autowired private com.whoisthegambleking.backend.configuration.AudioStorageProperties audioProperties;

    private AudioPresignedRequestResponse audio(long seconds) {
        return new TransactionTemplate(transactions).execute(tx -> audioService(clock(seconds)).playback(principal, gameId, 1));
    }

    private Map<String, Object> root() { return jdbc.queryForMap("SELECT * FROM game_sessions WHERE id=?", gameId); }
    private Instant expiry() {
        var value = jdbc.queryForObject("SELECT expires_at FROM game_sessions WHERE id=?", OffsetDateTime.class, gameId);
        return value == null ? null : value.toInstant();
    }

    private void counts(int phone, int fifty, int audience, int answer, int commands) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_phone_friend_uses WHERE session_id=?", Integer.class, gameId)).isEqualTo(phone);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_fifty_fifty_uses WHERE session_id=?", Integer.class, gameId)).isEqualTo(fifty);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_audience_uses WHERE session_id=?", Integer.class, gameId)).isEqualTo(audience);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_answers WHERE session_id=?", Integer.class, gameId)).isEqualTo(answer);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=?", Integer.class, gameId)).isEqualTo(commands);
    }

    private void saved(PhoneFriendResponse result, UUID request) {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var use = uses.findBySessionIdAndPlayerId(gameId, principal.playerId()).orElseThrow();
            var receipt = commands.findBySessionIdAndRequestId(gameId, request).orElseThrow();
            var response = responses.findById(use.getResponseId()).orElseThrow();
            assertThat(phoneMapper.toResponse(use, response, receipt)).isEqualTo(result);
            assertThat(use.getId().version()).isEqualTo(7);
            assertThat(use.getId().getMostSignificantBits() >>> 16).isEqualTo(result.usedAt().toEpochMilli());
            assertThat(receipt.getPhoneFriendId()).isEqualTo(use.getId());
            assertThat(receipt.getRecordedAt()).isEqualTo(result.usedAt());
            assertThat(receipt.getExpiresAt()).isEqualTo(result.expiresAt());
        });
    }

    private void preserved(Map<String, List<Map<String, Object>>> before, String... allowed) {
        var after = snapshot(); var changed = Set.of(allowed);
        before.forEach((table, rows) -> { if (!changed.contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows); });
    }

    private void noReceipt(UUID request) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_presentation_commands WHERE session_id=? AND request_id=?",
                Integer.class, gameId, request)).isZero();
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

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void competingPhoneUsesReplaySameRequestOrRejectAnotherWithoutSecondExtension(boolean timed, boolean sameRequest) throws Exception {
        game(timed); var before = snapshot(); long revisionBefore = ((Number) root().get("REVISION")).longValue();
        var results = overlap(() -> phone(5, HELP, false), () -> phone(6, sameRequest ? HELP : SECOND, true), false);
        var original = (PhoneFriendResponse) results.getFirst();
        assertThat(original.suggestedOption()).isEqualTo("A");
        assertThat(results.get(1)).isEqualTo(sameRequest ? original : ErrorCode.GAME_LIFELINE_ALREADY_USED);
        assertThat(expiry()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
        assertThat(root().get("REVISION")).isEqualTo(revisionBefore + (timed ? 1 : 0));
        counts(1, 0, 0, 0, 1); saved(original, HELP); assertThat(phoneDraws.get()).isEqualTo(1);
        var committed = snapshot(); assertThat(phone(100, HELP, true)).isEqualTo(original);
        assertThat(current(6).phoneFriend().suggestion()).isEqualTo(original);
        assertThat(snapshot()).isEqualTo(committed);
        preserved(before, "GAME_SESSIONS", "GAME_PHONE_FRIEND_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackPhoneCannotLeakAdviceOrExtensionToWaitingPhone(boolean timed) throws Exception {
        game(timed); var before = snapshot();
        var results = overlap(() -> phone(5, HELP, false), () -> phone(6, SECOND, true), true);
        assertThat(((PhoneFriendResponse) results.getFirst()).suggestedOption()).isEqualTo("A");
        var committed = (PhoneFriendResponse) results.get(1);
        assertThat(committed.suggestedOption()).isEqualTo("B"); assertThat(committed.usedAt()).isEqualTo(NOW.plusSeconds(6));
        assertThat(expiry()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
        saved(committed, SECOND); noReceipt(HELP); counts(1, 0, 0, 0, 1); assertThat(phoneDraws.get()).isEqualTo(2);
        preserved(before, "GAME_SESSIONS", "GAME_PHONE_FRIEND_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @CsvSource({"PHONE_FIRST_WRONG,true", "PHONE_FIRST_WRONG,false",
            "ANSWER_FIRST_CORRECT,true", "ANSWER_FIRST_CORRECT,false", "ANSWER_FIRST_WRONG,true", "ANSWER_FIRST_WRONG,false"})
    void phoneAndAnswerHonorObservedCommitOrderAndSavedExtendedWindow(String scenario, boolean timed) throws Exception {
        game(timed); var before = snapshot(); boolean phoneFirst = scenario.startsWith("PHONE");
        boolean correct = scenario.endsWith("CORRECT"); String option = correct ? "B" : "C";
        var results = overlap(phoneFirst ? () -> phone(5, HELP, false) : () -> answer(5, ANSWER, option),
                phoneFirst ? () -> answer(35, ANSWER, option) : () -> phone(6, HELP, true), false);
        var accepted = (GameAnswerResponse) results.get(phoneFirst ? 1 : 0);
        assertThat(accepted.outcome()).isEqualTo(correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG);
        assertThat(root().get("PHASE")).isEqualTo(correct ? "BETWEEN_QUESTIONS" : "FINISHED");
        assertThat(root().get("SCORE")).isEqualTo(correct ? 100L : 0L);
        assertThat(expiry()).isEqualTo(timed ? NOW.plusSeconds(phoneFirst ? 60 : 30) : null);
        if (phoneFirst) {
            var receipt = (PhoneFriendResponse) results.getFirst(); saved(receipt, HELP);
            assertThat(phone(100, HELP, true)).isEqualTo(receipt);
        } else assertThat(results.get(1)).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        assertThat(answer(100, ANSWER, option)).isEqualTo(accepted);
        counts(phoneFirst ? 1 : 0, 0, 0, 1, phoneFirst ? 2 : 1);
        assertThat(phoneDraws.get()).isEqualTo(phoneFirst ? 1 : 0);
        preserved(before, "GAME_SESSIONS", "GAME_PHONE_FRIEND_USES", "GAME_ANSWERS", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rollbackOfPhoneOrAnswerDoesNotCreatePhantomExtendedWindow(boolean phoneFirst) throws Exception {
        game(phoneFirst); var before = snapshot();
        var results = overlap(phoneFirst ? () -> phone(5, HELP, false) : () -> answer(5, ANSWER, "C"),
                phoneFirst ? () -> answer(35, ANSWER, "B") : () -> phone(6, HELP, true), true);
        if (phoneFirst) {
            assertThat(results.get(1)).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED);
            assertThat(snapshot()).isEqualTo(before); counts(0, 0, 0, 0, 0);
        } else {
            var committed = (PhoneFriendResponse) results.get(1); saved(committed, HELP);
            assertThat(root().get("PHASE")).isEqualTo("QUESTION_ACTIVE"); assertThat(root().get("SCORE")).isEqualTo(0L);
            assertThat(expiry()).isNull(); noReceipt(ANSWER); counts(1, 0, 0, 0, 1);
        }
    }

    @ParameterizedTest @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void phoneAndFiftyFiftyPreserveOriginalAdviceAndEachOriginalReceiptInBothOrders(boolean timed, boolean phoneFirst) throws Exception {
        game(timed); var before = snapshot();
        var results = overlap(phoneFirst ? () -> phone(5, HELP, false) : () -> fifty(5, SECOND),
                phoneFirst ? () -> fifty(6, SECOND) : () -> phone(6, HELP, false), false);
        var advice = (PhoneFriendResponse) results.get(phoneFirst ? 0 : 1);
        var fifty = (FiftyFiftyResponse) results.get(phoneFirst ? 1 : 0);
        assertThat(advice.suggestedOption()).isEqualTo(phoneFirst ? "A" : "C");
        assertThat(fifty.eliminatedOptions()).containsExactly("A", "D");
        saved(advice, HELP); counts(1, 1, 0, 0, 2);
        assertThat(expiry()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
        assertThat(current(6).phoneFriend().suggestion()).isEqualTo(advice);
        assertThat(current(6).fiftyFifty().eliminatedOptions()).isEqualTo(fifty.eliminatedOptions());
        var committed = snapshot();
        assertThat(phone(100, HELP, true)).isEqualTo(advice); assertThat(fifty(100, SECOND)).isEqualTo(fifty);
        assertThat(snapshot()).isEqualTo(committed);
        assertThat(phoneDraws.get()).isEqualTo(1); assertThat(fiftyDraws.get()).isEqualTo(1);
        preserved(before, "GAME_SESSIONS", "GAME_PHONE_FRIEND_USES", "GAME_FIFTY_FIFTY_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void phoneAndAudienceSerializeWithoutReplacingEitherOutcome(boolean phoneFirst) throws Exception {
        game(false); var before = snapshot();
        var results = overlap(phoneFirst ? () -> phone(5, HELP, false) : () -> audience(5, SECOND),
                phoneFirst ? () -> audience(6, SECOND) : () -> phone(6, HELP, false), false);
        var advice = (PhoneFriendResponse) results.get(phoneFirst ? 0 : 1);
        var poll = (AudienceResponse) results.get(phoneFirst ? 1 : 0);
        assertThat(advice.suggestedOption()).isEqualTo("A");
        assertThat(poll.percentages()).isEqualTo(Map.of("A", 24, "B", 26, "C", 25, "D", 25));
        assertThat(current(6).phoneFriend().suggestion()).isEqualTo(advice);
        assertThat(current(6).audience().percentages()).isEqualTo(poll.percentages());
        saved(advice, HELP); counts(1, 0, 1, 0, 2); assertThat(expiry()).isNull();
        preserved(before, "GAME_PHONE_FRIEND_USES", "GAME_AUDIENCE_USES", "GAME_PRESENTATION_COMMANDS");
    }

    @ParameterizedTest @CsvSource({"answer,true", "answer,false", "fifty,true", "fifty,false", "audience,true", "audience,false"})
    void sharedRequestIdBelongsOnlyToTheFirstCommittedAction(String other, boolean phoneFirst) throws Exception {
        game(false);
        Supplier<?> first = switch (other) { case "answer" -> () -> answer(5, HELP, "B"); case "fifty" -> () -> fifty(5, HELP); default -> () -> audience(5, HELP); };
        Supplier<?> second = switch (other) { case "answer" -> () -> answer(6, HELP, "B"); case "fifty" -> () -> fifty(6, HELP); default -> () -> audience(6, HELP); };
        var results = overlap(phoneFirst ? () -> phone(5, HELP, false) : first, phoneFirst ? second : () -> phone(6, HELP, true), false);
        assertThat(results.get(1)).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        counts(phoneFirst ? 1 : 0, !phoneFirst && other.equals("fifty") ? 1 : 0,
                !phoneFirst && other.equals("audience") ? 1 : 0, !phoneFirst && other.equals("answer") ? 1 : 0, 1);
        assertThat(expiry()).isNull(); assertThat(phoneDraws.get()).isEqualTo(phoneFirst ? 1 : 0);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void rolledBackCrossHelpDoesNotReserveSharedRequestOrLeakItsMapping(boolean phoneFirst) throws Exception {
        game(false);
        var results = overlap(phoneFirst ? () -> phone(5, HELP, false) : () -> fifty(5, HELP),
                phoneFirst ? () -> fifty(6, HELP) : () -> phone(6, HELP, false), true);
        if (phoneFirst) {
            assertThat(((FiftyFiftyResponse) results.get(1)).eliminatedOptions()).containsExactly("A", "D");
            assertThat(current(6).phoneFriend().used()).isFalse(); counts(0, 1, 0, 0, 1);
        } else {
            var advice = (PhoneFriendResponse) results.get(1); assertThat(advice.suggestedOption()).isEqualTo("A");
            saved(advice, HELP); assertThat(current(6).fiftyFifty().used()).isFalse(); counts(1, 0, 0, 0, 1);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void clockIsSampledAfterWaitingForSessionAtExactExpiryOrLongUntimedUse(boolean timed) throws Exception {
        game(timed); var before = snapshot(); var now = new AtomicReference<>(NOW.plusSeconds(5));
        var advancing = mock(Clock.class); when(advancing.instant()).thenAnswer(call -> now.get());
        var results = overlap(() -> { games.lockCurrentByIdAndPlayerId(gameId, principal.playerId()).orElseThrow(); return "LOCKED"; },
                () -> phoneService(advancing, true).use(principal, gameId, HELP, 1), false,
                () -> now.set(NOW.plusSeconds(timed ? 30 : 172800)));
        if (timed) { assertThat(results.get(1)).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED); assertThat(snapshot()).isEqualTo(before); }
        else {
            var advice = (PhoneFriendResponse) results.get(1); assertThat(advice.usedAt()).isEqualTo(NOW.plusSeconds(172800));
            saved(advice, HELP); assertThat(expiry()).isNull();
        }
        assertThat(phoneDraws.get()).isEqualTo(timed ? 0 : 1);
    }

    @Test void familyRevokedWhilePhoneWaitsRejectsBeforeGeneratingAnyAdvice() throws Exception {
        game(false); var before = snapshot();
        var results = overlap(() -> { identities.lock(principal);
            credentials.lockCurrentFamily(principal.authSessionId(), principal.playerId()).orElseThrow().revoke(NOW.plusSeconds(5)); return "REVOKED"; },
                () -> phone(6, HELP, true), false);
        assertThat(results.get(1)).isEqualTo(ErrorCode.UNAUTHENTICATED); counts(0, 0, 0, 0, 0);
        assertThat(phoneDraws.get()).isZero(); preserved(before, "AUTH_SESSIONS");
    }

    @ParameterizedTest @ValueSource(strings = {"advisor", "text"})
    void eligibilityCommittedDuringAdvisorWaitIsRefreshedBeforeConsumption(String disabled) throws Exception {
        game(true); var before = snapshot();
        var results = overlap(() -> {
            var advisor = advisors.lockCurrent(advisorId).orElseThrow();
            if (disabled.equals("advisor")) advisor.changeEnabled(false, NOW.plusSeconds(5));
            else responses.lockCurrent(responseIds.get(1)).orElseThrow().disable(NOW.plusSeconds(5));
            return "DISABLED";
        }, () -> phone(6, HELP, true), false);
        assertThat(results.get(1)).isEqualTo(ErrorCode.GAME_LIFELINE_CONTENT_UNAVAILABLE);
        counts(0, 0, 0, 0, 0); assertThat(expiry()).isEqualTo(NOW.plusSeconds(30));
        preserved(before, disabled.equals("advisor") ? "ADVISORS" : "ADVISOR_RESPONSES");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void clockIsSampledAgainAfterAdvisorWaitBeforeGrantingExtension(boolean timed) throws Exception {
        game(timed); var now = new AtomicReference<>(NOW.plusSeconds(5)); var advancing = mock(Clock.class);
        when(advancing.instant()).thenAnswer(call -> now.get()); var before = snapshot();
        var results = overlap(() -> { advisors.lockCurrent(advisorId).orElseThrow(); return "LOCKED"; },
                () -> phoneService(advancing, true).use(principal, gameId, HELP, 1), false,
                () -> now.set(NOW.plusSeconds(timed ? 30 : 172800)));
        if (timed) { assertThat(results.get(1)).isEqualTo(ErrorCode.GAME_ANSWER_EXPIRED); assertThat(snapshot()).isEqualTo(before); }
        else { var advice = (PhoneFriendResponse) results.get(1); saved(advice, HELP);
            assertThat(advice.usedAt()).isEqualTo(NOW.plusSeconds(172800)); assertThat(expiry()).isNull(); }
        assertThat(phoneDraws.get()).isEqualTo(1);
    }

    @Test void audioDisableCommittedDuringLockWaitCannotMintCapability() throws Exception {
        game(false); var advice = phone(5, HELP, true); var before = snapshot(); clearInvocations(audioStorage);
        var results = overlap(() -> {
            advisors.lockCurrent(advisorId).orElseThrow(); responses.lockCurrent(advice.responseId()).orElseThrow();
            var publication = publications.lockCurrent(advice.responseId()).orElseThrow();
            assets.lockCurrent(publication.getAsset().getId()).orElseThrow().disable(NOW.plusSeconds(6)); return "DISABLED";
        }, () -> audio(7), false);
        assertThat(results.get(1)).isEqualTo(ErrorCode.AUDIO_ASSET_STATE_CONFLICT);
        verifyNoInteractions(audioStorage); assertThat(expiry()).isNull(); preserved(before, "AUDIO_ASSETS");
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void audioWindowCannotBeRenewedAfterAnObservedLockWait(boolean timed) throws Exception {
        game(timed); phone(5, HELP, true); var before = snapshot(); clearInvocations(audioStorage);
        var now = new AtomicReference<>(NOW.plusSeconds(6)); var advancing = mock(Clock.class);
        when(advancing.instant()).thenAnswer(call -> now.get());
        var results = overlap(() -> { advisors.lockCurrent(advisorId).orElseThrow(); return "LOCKED"; },
                () -> audioService(advancing).playback(principal, gameId, 1), false,
                () -> now.set(NOW.plusSeconds(timed ? 60 : 65)));
        assertThat(results.get(1)).isEqualTo(ErrorCode.AUDIO_PLAYBACK_EXPIRED);
        assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void audioWaitsForPhoneCommitAndCannotReadARolledBackOutcome(boolean rollbackPhone) throws Exception {
        game(false); var before = snapshot(); clearInvocations(audioStorage);
        var results = overlap(() -> phone(5, HELP, true), () -> audio(6), rollbackPhone);
        if (rollbackPhone) {
            assertThat(results.get(1)).isEqualTo(ErrorCode.GAME_SESSION_STATE_CONFLICT);
            assertThat(snapshot()).isEqualTo(before); verifyNoInteractions(audioStorage);
        } else {
            var url = (AudioPresignedRequestResponse) results.get(1); assertThat(url.expiresAt()).isEqualTo(NOW.plusSeconds(65));
            assertThat(url.url().getHost()).isEqualTo("audio.example.invalid");
            saved((PhoneFriendResponse) results.getFirst(), HELP); counts(1, 0, 0, 0, 1);
        }
        assertThat(expiry()).isNull();
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void backgroundCandidatesAndRepeatedReloadUseExtendedDeadlineOrUntimedNoop(boolean timed) {
        game(timed); var advice = phone(5, HELP, false); var original = snapshot();
        audioNow = NOW.plusSeconds(30); var early = batches.runBatch();
        assertThat(early.selected()).isZero(); assertThat(early.failed()).isZero(); assertThat(snapshot()).isEqualTo(original);
        audioNow = NOW.plusSeconds(timed ? 60 : 172800); var due = batches.runBatch();
        assertThat(due.selected()).isEqualTo(timed ? 1 : 0); assertThat(due.processed()).isEqualTo(timed ? 1 : 0); assertThat(due.failed()).isZero();
        var settled = snapshot(); var reloaded = current(timed ? 60 : 172800);
        assertThat(reloaded.phase()).isEqualTo(timed ? GameSessionPhase.FINISHED : GameSessionPhase.QUESTION_ACTIVE);
        assertThat(reloaded.expiresAt()).isEqualTo(timed ? NOW.plusSeconds(60) : null);
        assertThat(reloaded.phoneFriend().suggestion()).isEqualTo(advice);
        assertThat(phone(timed ? 61 : 172801, HELP, true)).isEqualTo(advice);
        assertThat(batches.runBatch().selected()).isZero(); assertThat(snapshot()).isEqualTo(settled);
        counts(1, 0, 0, timed ? 1 : 0, 1); assertThat(phoneDraws.get()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings = {"phone", "audience", "fifty"})
    void earlierClockCannotCommitAnActionAfterACommittedOtherHelp(String second) throws Exception {
        game(false); var before = snapshot();
        var results = overlap(second.equals("phone") ? () -> audience(6, SECOND) : () -> phone(6, HELP, true),
                second.equals("phone") ? () -> phone(5, HELP, true) : second.equals("audience") ? () -> audience(5, SECOND) : () -> fifty(5, SECOND), false);
        assertThat(results.get(1)).isEqualTo(ErrorCode.INTERNAL_ERROR);
        counts(second.equals("phone") ? 0 : 1, 0, second.equals("phone") ? 1 : 0, 0, 1);
        preserved(before, "GAME_PHONE_FRIEND_USES", "GAME_AUDIENCE_USES", "GAME_PRESENTATION_COMMANDS");
    }
}
