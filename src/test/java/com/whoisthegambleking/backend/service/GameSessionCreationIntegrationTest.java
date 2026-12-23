package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.GameSessionQuestion;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;

/** Real service transactions with committed fixtures; shared offline H2 context. */
class GameSessionCreationIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionCreationService creation;
    @Autowired private GameRuleVersionService versions;
    @Autowired private GameSessionRepository games;
    @Autowired private FixedChallengeRuleService fixedRules;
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
                account = new Account("creation@example.test", "fixture-hash", AccountRole.PLAYER, NOW);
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
        jdbc.update("INSERT INTO categories(code) VALUES ('F22_CREATE')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F22_CREATE'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SHARED')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        for (String source : List.of("F22_CREATE_Z", "F22_CREATE_A")) {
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
                "creation_" + tier, "a".repeat(64), timestamp);
        return id;
    }

    @AfterEach void removeOnlyOwnedGameAndCatalogFixtures() {
        for (PlayerPrincipal actor : new PlayerPrincipal[]{guest, member}) {
            if (actor == null) continue;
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

    private void unchangedOutsideGames(Map<String, List<Map<String, Object>>> before) {
        var after = snapshot();
        before.forEach((table, rows) -> {
            if (!List.of("GAME_SESSIONS", "GAME_SESSION_QUESTIONS").contains(table)) assertThat(after.get(table)).as(table).isEqualTo(rows);
        });
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void createsAndCommitsOneOwnedRunWithSavedTimingAndOrderedVersionsForGuestOrAccount(boolean timed) {
        var actor = timed ? guest : member; var before = snapshot(); UUID request = new UUID(0, 1);
        UUID id = creation.create(actor, request, timed);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var saved = games.findByIdAndPlayerId(id, actor.playerId()).orElseThrow();
            assertThat(saved.getRuleSet().getId()).isEqualTo(ruleId);
            assertThat(saved.isTimerEnabled()).isEqualTo(timed);
            assertThat(saved.getCreateRequestId()).isEqualTo(request);
            assertThat(saved.getCreatedAt()).isEqualTo(NOW);
            assertThat(saved.getActivePlayerId()).isEqualTo(actor.playerId());
            assertThat(saved.getQuestions()).extracting(GameSessionQuestion::getQuestionVersionId).containsExactlyElementsOf(versionIds);
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions", Integer.class)).isEqualTo(2);
        unchangedOutsideGames(before);
    }

    @Test void omittedChoiceUsesRuleDefaultWhileExplicitChoiceOverridesIt() {
        UUID defaultFalse = activate(false);
        UUID omitted = creation.create(guest, new UUID(0, 1), null);
        UUID explicit = creation.create(member, new UUID(0, 1), true);
        assertThat(jdbc.queryForObject("SELECT timer_enabled FROM game_sessions WHERE id=?", Boolean.class, omitted)).isFalse();
        assertThat(jdbc.queryForObject("SELECT timer_enabled FROM game_sessions WHERE id=?", Boolean.class, explicit)).isTrue();
        assertThat(jdbc.queryForList("SELECT rule_set_id FROM game_sessions", UUID.class)).containsOnly(defaultFalse);
        var before = snapshot();
        assertThat(creation.create(guest, new UUID(0, 1), false)).isEqualTo(omitted);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void releasedRunReplaysItsOriginalDefaultAndVersionIdsAfterActivationAndCatalogChanges() {
        UUID request = new UUID(0, 1); UUID id = creation.create(guest, request, null);
        var fixedId = fixedRules.initialize();
        assertThat(fixedId).isNotEqualTo(ruleId);
        assertThat(jdbc.queryForObject("SELECT rule_set_id FROM game_rule_activations", UUID.class)).isEqualTo(fixedId);
        jdbc.update("UPDATE questions SET status='DISABLED',revision=revision+1 WHERE id=?", questionIds.getFirst());
        jdbc.update("UPDATE game_sessions SET active_player_id=NULL,revision=revision+1 WHERE id=?", id);
        var before = snapshot();
        assertThat(creation.create(guest, request, null)).isEqualTo(id);
        assertThat(creation.create(guest, request, true)).isEqualTo(id);
        var error = catchThrowableOfType(AppException.class, () -> creation.create(guest, request, false));
        assertThat(error).isNotNull(); assertThat(error.getErrorCode()).isEqualTo(ErrorCode.REQUEST_ID_CONFLICT);
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"revoked", "locked-account", "foreign-family"})
    void authorizesCurrentIdentityAndSessionBeforeReturningAnySavedReplay(String scenario) {
        var actor = scenario.equals("locked-account") ? member : guest;
        UUID request = new UUID(0, 1); creation.create(actor, request, true);
        switch (scenario) {
            case "revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at=created_at,revision=revision+1 WHERE id=?", actor.authSessionId());
            case "locked-account" -> jdbc.update("UPDATE accounts SET status='LOCKED',revision=revision+1 WHERE id=?", actor.accountId());
            case "foreign-family" -> actor = new PlayerPrincipal(guest.playerId(), PrincipalType.GUEST, null, member.authSessionId(), null);
            default -> throw new AssertionError(scenario);
        }
        var deniedActor = actor; var before = snapshot();
        var error = catchThrowableOfType(AppException.class, () -> creation.create(deniedActor, request, true));
        assertThat(error).isNotNull();
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("locked-account") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void lateQuestionInsertFailureRollsBackWholeCreationTransaction() {
        var before = snapshot();
        jdbc.execute("ALTER TABLE game_session_questions ADD CONSTRAINT f22_creation_test_failure CHECK (question_number <> 2)");
        try {
            assertThatThrownBy(() -> creation.create(guest, new UUID(0, 1), true)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE game_session_questions DROP CONSTRAINT f22_creation_test_failure"); }
    }

    @Test void genuineSelectionShortageDoesNotLeaveAnActiveReservationOrParent() {
        jdbc.update("UPDATE questions SET status='DISABLED',revision=revision+1 WHERE id=?", questionIds.getFirst());
        var before = snapshot();
        var failure = catchThrowableOfType(AppException.class, () -> creation.create(guest, new UUID(0, 1), true));
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_QUESTIONS);
        assertThat(snapshot()).isEqualTo(before);
    }

    private Outcome attempt(UUID request, Boolean timed) {
        try { return new Outcome(creation.create(guest, request, timed), null); }
        catch (AppException failure) { return new Outcome(null, failure.getErrorCode()); }
    }

    @ParameterizedTest @ValueSource(strings = {"same", "different-request", "different-timing"})
    void playerLockSerializesConcurrentRequestsIntoOneRunOrAConsistentReplay(String scenario) throws Exception {
        UUID first = new UUID(0, 1);
        UUID second = scenario.equals("different-request") ? new UUID(0, 2) : first;
        boolean secondTimed = !scenario.equals("different-timing");
        var before = snapshot();
        List<Outcome> results = contend(guest.playerId(), List.of(() -> attempt(first, true), () -> attempt(second, secondTimed)));
        if (scenario.equals("same")) {
            assertThat(results).allSatisfy(result -> assertThat(result.error()).isNull());
            assertThat(results.getFirst().id()).isEqualTo(results.get(1).id());
        } else {
            assertThat(results.stream().filter(result -> result.id() != null)).hasSize(1);
            assertThat(results.stream().map(Outcome::error).filter(java.util.Objects::nonNull).toList()).containsExactly(
                    scenario.equals("different-request") ? ErrorCode.ACTIVE_GAME_SESSION_EXISTS : ErrorCode.REQUEST_ID_CONFLICT);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions WHERE active_player_id=?", Integer.class, guest.playerId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions", Integer.class)).isEqualTo(2);
        UUID winner = results.stream().map(Outcome::id).filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        assertThat(jdbc.queryForObject("SELECT id FROM game_sessions", UUID.class)).isEqualTo(winner);
        unchangedOutsideGames(before);
    }

    @ParameterizedTest @ValueSource(strings = {"disabled", "new-version"})
    void selectedQuestionLocksDetectCatalogChangesCommittedWhileCreationWaits(String scenario) throws Exception {
        // A sorts before Z despite being inserted second, matching the existing import's Java lock order.
        long question = questionIds.get(1);
        var changed = new CountDownLatch(1); var release = new CountDownLatch(1);
        var expected = new AtomicReference<Map<String, List<Map<String, Object>>>>();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                if (scenario.equals("disabled")) {
                    jdbc.update("UPDATE questions SET status='DISABLED',revision=revision+1 WHERE id=?", question);
                } else {
                    version(question, 2, 2);
                    jdbc.update("UPDATE questions SET current_version=2,revision=revision+1 WHERE id=?", question);
                }
                expected.set(snapshot()); changed.countDown(); waitFor(release);
            }));
            waitFor(changed);
            var creator = executor.submit(() -> attempt(new UUID(0, 1), true));
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(creator.get(5, TimeUnit.SECONDS)).isEqualTo(new Outcome(null, ErrorCode.CONCURRENT_MODIFICATION));
            assertThat(snapshot()).isEqualTo(expected.get());
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private record Outcome(UUID id, ErrorCode error) {}
    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }
}
