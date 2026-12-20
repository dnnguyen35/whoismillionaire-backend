package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.entity.GameSessionQuestion;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.service.GameRuleVersionService;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** Real aggregate/repository boundaries; no test-wide transaction can conceal missing commits. */
class GameSessionPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private GameSessionRepository games;
    @Autowired private GameRuleVersionService ruleVersions;
    private UUID playerId;
    private UUID otherPlayerId;
    private UUID ruleId;
    private long category;
    private long subcategory;
    private final List<Long> questionIds = new ArrayList<>();
    private final List<UUID> gameIds = new ArrayList<>();
    private final List<QuestionSelectionCandidate> selected = new ArrayList<>();

    @BeforeEach void committedFixtures() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var player = new Player("First player", AvatarCode.AVATAR_01, NOW);
            var other = new Player("Second player", AvatarCode.AVATAR_02, NOW);
            entities.persist(player); entities.persist(other);
            playerId = player.getId(); otherPlayerId = other.getId();
        });
        ruleId = ruleVersions.create(new GameRuleRequest(List.of(new GameRuleRequest.Tier(2, 30),
                new GameRuleRequest.Tier(0, 45), new GameRuleRequest.Tier(0, 60)),
                List.of(new GameRuleRequest.Level(100L, false), new GameRuleRequest.Level(200L, true)),
                10, 86400, true, true, true));
        jdbc.update("INSERT INTO categories(code) VALUES ('F22_PERSIST')");
        category = jdbc.queryForObject("SELECT id FROM categories WHERE code='F22_PERSIST'", Long.class);
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,'SUBCATEGORY')", category);
        subcategory = jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=?", Long.class, category);
        var timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);
        for (int number = 1; number <= 2; number++) {
            String source = "F22_PERSIST_" + number;
            jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,'ACTIVE',1,?,?)",
                    source, timestamp, timestamp);
            long question = jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
            questionIds.add(question);
            UUID version = UuidCreator.getTimeOrderedEpoch(NOW);
            jdbc.update("""
                    INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                        question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                    VALUES (?,?,1,1,?,?,?,?, 'Fixture question','A','B','C','D','A','Fixture explanation',?,?,?)
                    """, version, question, number, category, subcategory, "VN", "fixture_" + number, "a".repeat(64), timestamp);
            selected.add(new QuestionSelectionCandidate(question, version, 1, number, subcategory, "fixture_" + number));
        }
    }

    @AfterEach void removeOnlyOwnedCommittedGameAndCatalogFixtures() {
        for (UUID id : gameIds) {
            jdbc.update("DELETE FROM game_session_questions WHERE session_id=?", id);
            jdbc.update("DELETE FROM game_sessions WHERE id=?", id);
        }
        for (long id : questionIds) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", id);
            jdbc.update("DELETE FROM questions WHERE id=?", id);
        }
        if (subcategory != 0) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategory);
        if (category != 0) jdbc.update("DELETE FROM categories WHERE id=?", category);
    }

    private GameSession aggregate(UUID owner, UUID requestId, boolean timed, List<QuestionSelectionCandidate> selection) {
        var game = new GameSession(entities.getReference(Player.class, owner), entities.getReference(GameRuleSet.class, ruleId),
                timed, requestId, selection, NOW);
        gameIds.add(game.getId());
        return game;
    }

    private UUID insert(UUID owner, UUID requestId, boolean timed) {
        return new TransactionTemplate(transactions).execute(tx -> {
            var game = aggregate(owner, requestId, timed, selected);
            games.insert(game); games.flush(); return game.getId();
        });
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void committedRoundTripKeepsTimingRuleAndOrderedScalarVersionIdsWithoutLoadingAnswers(boolean timed) {
        UUID request = new UUID(0, 1);
        var input = new ArrayList<>(selected.reversed());
        UUID id = new TransactionTemplate(transactions).execute(tx -> {
            var game = aggregate(playerId, request, timed, input);
            games.insert(game); input.clear(); return game.getId();
        });
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var loaded = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
            assertThat(loaded.getMode()).isEqualTo(GameMode.CHALLENGE);
            assertThat(loaded.isTimerEnabled()).isEqualTo(timed);
            assertThat(loaded.getCreateRequestId()).isEqualTo(request);
            assertThat(loaded.getCreatedAt()).isEqualTo(NOW);
            assertThat(loaded.getActivePlayerId()).isEqualTo(playerId);
            assertThat(loaded.getRevision()).isZero();
            assertThat(loaded.getPlayer().getId()).isEqualTo(playerId);
            assertThat(loaded.getRuleSet().getId()).isEqualTo(ruleId);
            assertThat(Hibernate.isInitialized(loaded.getPlayer())).isFalse();
            assertThat(Hibernate.isInitialized(loaded.getRuleSet())).isFalse();
            assertThat(entities.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(loaded, "questions")).isFalse();
            assertThat(loaded.getQuestions()).extracting(GameSessionQuestion::getQuestionNumber).containsExactly(1, 2);
            assertThat(loaded.getQuestions()).extracting(GameSessionQuestion::getQuestionId)
                    .containsExactly(selected.get(1).questionId(), selected.getFirst().questionId());
            assertThat(loaded.getQuestions()).extracting(GameSessionQuestion::getQuestionVersionId)
                    .containsExactly(selected.get(1).versionId(), selected.getFirst().versionId());
            assertThat(loaded.getQuestions()).allSatisfy(question -> {
                assertThat(question.getId().version()).isEqualTo(7);
                assertThat(question.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
            });
            assertThat(entities.unwrap(Session.class).getStatistics().getEntityCount()).isEqualTo(3);
        });
    }

    @Test void ownedLookupsSeparateRequestsAndReturnTheActiveRunRatherThanReleasedHistory() {
        UUID request = new UUID(0, 1);
        UUID history = insert(playerId, request, true);
        jdbc.update("UPDATE game_sessions SET active_player_id=NULL,revision=revision+1 WHERE id=?", history);
        UUID active = insert(playerId, new UUID(0, 2), false);
        UUID other = insert(otherPlayerId, request, true);
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(games.findByCreateRequestIdAndPlayerId(request, playerId).orElseThrow().getId()).isEqualTo(history);
            assertThat(games.findByCreateRequestIdAndPlayerId(request, otherPlayerId).orElseThrow().getId()).isEqualTo(other);
            assertThat(games.findActiveByPlayerId(playerId).orElseThrow().getId()).isEqualTo(active);
            assertThat(games.findByIdAndPlayerId(history, playerId).orElseThrow().getActivePlayerId()).isNull();
            assertThat(games.findByIdAndPlayerId(history, otherPlayerId)).isEmpty();
            assertThat(games.findByCreateRequestIdAndPlayerId(new UUID(0, 3), playerId)).isEmpty();
            assertThat(games.findActiveByPlayerId(new UUID(0, 3))).isEmpty();
            assertThat(games.lockCurrentByIdAndPlayerId(history, otherPlayerId)).isEmpty();
            assertThat(games.lockCurrentByIdAndPlayerId(new UUID(0, 3), playerId)).isEmpty();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void rollbackRemovesFlushedParentAndCascadedQuestionsTogether() {
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            games.insert(aggregate(playerId, new UUID(0, 1), true, selected)); games.flush();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_session_questions", Integer.class)).isEqualTo(2);
            tx.setRollbackOnly();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void mismatchedVersionPairRollsBackTheWholeJpaAggregate() {
        var before = snapshot();
        var wrong = new QuestionSelectionCandidate(Long.MAX_VALUE, selected.get(1).versionId(),
                1, 2, subcategory, "fixture_2");
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            games.insert(aggregate(playerId, new UUID(0, 1), true, List.of(selected.getFirst(), wrong)));
            games.flush();
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void uniqueActiveOwnerAlsoRejectsSecondJpaInsertWithDifferentTiming() {
        insert(playerId, new UUID(0, 1), true); var before = snapshot();
        assertThatThrownBy(() -> insert(playerId, new UUID(0, 2), false)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void constructorRejectsAnIncompleteSelectionWithoutPartialWrites() {
        var before = snapshot();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx ->
                aggregate(playerId, new UUID(0, 1), true, List.of(selected.getFirst()))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void immutableCreationAndSelectedVersionHistorySurviveManagedEditsAndCatalogStatusChanges() {
        UUID id = insert(playerId, new UUID(0, 1), false);
        jdbc.update("UPDATE questions SET status='DISABLED' WHERE id=?", selected.getFirst().questionId());
        var before = snapshot();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var loaded = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThatThrownBy(() -> loaded.getQuestions().clear()).isInstanceOf(UnsupportedOperationException.class);
            ReflectionTestUtils.setField(loaded, "timerEnabled", true);
            ReflectionTestUtils.setField(loaded, "createRequestId", new UUID(0, 2));
            ReflectionTestUtils.setField(loaded, "createdAt", NOW.plusSeconds(1));
            ReflectionTestUtils.setField(loaded, "player", entities.getReference(Player.class, otherPlayerId));
            ReflectionTestUtils.setField(loaded.getQuestions().getFirst(), "questionVersionId", selected.get(1).versionId());
            ReflectionTestUtils.setField(loaded.getQuestions().getFirst(), "questionNumber", 99);
            games.flush(); entities.clear();
            var fresh = games.findByIdAndPlayerId(id, playerId).orElseThrow();
            assertThat(fresh.isTimerEnabled()).isFalse();
            assertThat(fresh.getCreateRequestId()).isEqualTo(new UUID(0, 1));
            assertThat(fresh.getQuestions()).extracting(GameSessionQuestion::getQuestionVersionId)
                    .containsExactly(selected.getFirst().versionId(), selected.get(1).versionId());
        });
        // Hibernate advances the version for an in-memory association edit even though its FK is read-only.
        // Assert that single metadata change explicitly; all creation fields and other rows must stay intact.
        before.get("GAME_SESSIONS").getFirst().put("REVISION", 1L);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void ownedWriteLockWaitsForConcurrentCommitAndRefreshesPreloadedRevisionAndActiveMarker() throws Exception {
        UUID id = insert(playerId, new UUID(0, 1), true);
        var preloaded = new CountDownLatch(1); var updated = new CountDownLatch(1); var release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var reader = executor.submit(() -> new TransactionTemplate(transactions).execute(tx -> {
                var stale = games.findByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(stale.getRevision()).isZero(); preloaded.countDown(); waitFor(updated);
                var fresh = games.lockCurrentByIdAndPlayerId(id, playerId).orElseThrow();
                assertThat(fresh).isSameAs(stale);
                assertThat(fresh.getActivePlayerId()).isNull();
                return fresh.getRevision();
            }));
            var writer = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                waitFor(preloaded);
                jdbc.update("UPDATE game_sessions SET active_player_id=NULL,revision=revision+1 WHERE id=?", id);
                updated.countDown(); waitFor(release);
            }));
            waitFor(updated);
            await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                            .isGreaterThanOrEqualTo(1));
            release.countDown(); writer.get(5, TimeUnit.SECONDS);
            assertThat(reader.get(5, TimeUnit.SECONDS)).isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT revision FROM game_sessions WHERE id=?", Long.class, id)).isEqualTo(1L);
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }
}
