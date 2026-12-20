package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AudioAssetStatus;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import jakarta.persistence.OptimisticLockException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** Real V20 ORM checks; review fixtures do not implement F31 approval or file validation. */
class AudioAssetPersistenceTest extends AuthenticationHttpSupport {
    private static final long MIB = 1024 * 1024;
    private static final long DEFAULT_LIMIT = 20 * MIB;
    @Autowired private AudioAssetRepository assets;
    @Autowired private AudioUploadPolicyRepository policies;
    @Autowired private EntityManagerFactory entityManagers;
    @Autowired private Clock clock;
    private Long categoryId;
    private Long subcategoryId;
    private Long questionId;
    private UUID oldVersionId;
    private UUID oldResponseId;
    private UUID currentResponseId;
    private UUID advisorId;
    private UUID creatorId;
    private UUID updaterId;
    private UUID policyId;

    @BeforeEach
    void committedHistoricalContent() {
        tx().executeWithoutResult(status -> {
            var category = new Category("F30_3_AUDIO");
            entities.persist(category); categoryId = category.getId();
            var subcategory = new Subcategory(category, "AUDIO");
            entities.persist(subcategory); subcategoryId = subcategory.getId();
            var question = new Question("F30_3_AUDIO", clock.instant());
            entities.persist(question); questionId = question.getId();
            var data = new QuestionImportRequest("F30_3_AUDIO", 1, 1, "AUDIO", "AUDIO", "VN",
                    "Saved question", Map.of("A", "First", "B", "Second", "C", "Third", "D", "Fourth"),
                    "A", "Explanation", "f30_3_audio");
            var old = new QuestionVersion(question, category, subcategory, data, "a".repeat(64), clock.instant());
            entities.persist(old); oldVersionId = old.getId();
            question.nextVersion(clock.instant().plusSeconds(1));
            var current = new QuestionVersion(question, category, subcategory, data, "b".repeat(64), clock.instant().plusSeconds(1));
            entities.persist(current);
            var advisor = new Advisor("Audio advisor", clock.instant());
            entities.persist(advisor); advisorId = advisor.getId();
            var oldResponse = new AdvisorResponse(advisor, old, AdvisorResponseRole.PHONE_A_FRIEND,
                    "B", "Historical advice", clock.instant());
            entities.persist(oldResponse); oldResponseId = oldResponse.getId();
            var currentResponse = new AdvisorResponse(advisor, current, AdvisorResponseRole.PHONE_A_FRIEND,
                    "B", "Replacement advice", clock.instant().plusSeconds(1));
            entities.persist(currentResponse); currentResponseId = currentResponse.getId();
            var creator = new Account("f30-3-creator@example.test", "fixture-hash", AccountRole.ADMIN, clock.instant());
            entities.persist(creator); creatorId = creator.getId();
            var updater = new Account("f30-3-updater@example.test", "fixture-hash", AccountRole.ADMIN, clock.instant());
            entities.persist(updater); updaterId = updater.getId();
        });
    }

    @AfterEach
    void removeOnlyOwnedFixtures() {
        if (oldResponseId != null) jdbc.update("DELETE FROM audio_assets WHERE advisor_response_id IN (?,?)", oldResponseId, currentResponseId);
        if (policyId != null) jdbc.update("DELETE FROM audio_upload_policies WHERE id=?", policyId);
        if (advisorId != null) {
            jdbc.update("DELETE FROM advisor_responses WHERE advisor_id=?", advisorId);
            jdbc.update("DELETE FROM advisors WHERE id=?", advisorId);
        }
        if (questionId != null) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", questionId);
            jdbc.update("DELETE FROM questions WHERE id=?", questionId);
        }
        if (subcategoryId != null) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategoryId);
        if (categoryId != null) jdbc.update("DELETE FROM categories WHERE id=?", categoryId);
        if (creatorId != null) jdbc.update("DELETE FROM accounts WHERE id=?", creatorId);
        if (updaterId != null) jdbc.update("DELETE FROM accounts WHERE id=?", updaterId);
    }

    @Test
    void committedReloadPreservesClockUuidMeasurementsAndLazyHistoricalBindings() {
        Instant created = clock.instant().plusMillis(123);
        UUID id = tx().execute(status -> {
            createPolicy();
            return audio(oldResponseId, 15 * MIB, DEFAULT_LIMIT, created).getId();
        });
        var before = snapshot();
        var history = history();
        tx().executeWithoutResult(status -> {
            var asset = assets.findById(id).orElseThrow();
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(created.toEpochMilli());
            assertThat(asset.getStorageKey()).isEqualTo(id + ".mp3");
            assertThat(asset.getContentType()).isEqualTo("audio/mpeg");
            assertThat(asset.getByteSize()).isEqualTo(15 * MIB);
            assertThat(asset.getAcceptedMaxBytes()).isEqualTo(DEFAULT_LIMIT);
            assertThat(asset.getDurationMillis()).isEqualTo(180_001);
            assertThat(asset.getContentSha256()).isEqualTo("c".repeat(64));
            assertThat(asset.getStatus()).isEqualTo(AudioAssetStatus.DRAFT);
            assertThat(asset.getApprovedAt()).isNull();
            assertThat(asset.getApprovedByAccount()).isNull();
            assertThat(asset.getRevision()).isZero();
            assertThat(asset.getCreatedAt()).isEqualTo(created);
            assertThat(asset.getUpdatedAt()).isEqualTo(created);
            assertThat(Hibernate.isInitialized(asset.getAdvisorResponse())).isFalse();
            assertThat(Hibernate.isInitialized(asset.getUploadPolicy())).isFalse();
            assertThat(Hibernate.isInitialized(asset.getUploadedByAccount())).isFalse();
            assertThat(asset.getAdvisorResponse().getId()).isEqualTo(oldResponseId);
            assertThat(asset.getUploadedByAccount().getId()).isEqualTo(creatorId);
            assertThat(Hibernate.isInitialized(asset.getAdvisorResponse())).isFalse();
            assertThat(Hibernate.isInitialized(asset.getUploadedByAccount())).isFalse();
            var response = asset.getAdvisorResponse();
            assertThat(response.getQuestionVersion().getId()).isEqualTo(oldVersionId);
            assertThat(response.getQuestionVersion().getVersion()).isEqualTo(1);
            assertThat(response.getQuestionVersion().getQuestion().getCurrentVersion()).isEqualTo(2);
            assertThat(response.getSuggestedOption()).isEqualTo("B");
            assertThat(response.getContentText()).isEqualTo("Historical advice");
            var policy = asset.getUploadPolicy();
            assertThat(policy.getId().version()).isEqualTo(7);
            assertThat(policy.getId().getMostSignificantBits() >>> 16).isEqualTo(clock.instant().toEpochMilli());
            assertThat(policy.getPolicyKey()).isEqualTo(AudioUploadPolicy.POLICY_KEY);
            assertThat(policy.getMaxUploadBytes()).isEqualTo(DEFAULT_LIMIT);
            assertThat(policy.getCreatedAt()).isEqualTo(clock.instant());
            assertThat(policy.getUpdatedAt()).isEqualTo(clock.instant());
            assertThat(policy.getRevision()).isZero();
            assertThat(Hibernate.isInitialized(policy.getCreatedByAccount())).isFalse();
            assertThat(policy.getCreatedByAccount().getId()).isEqualTo(creatorId);
            assertThat(policy.getUpdatedByAccount().getId()).isEqualTo(creatorId);
        });
        assertThat(snapshot()).isEqualTo(before);
        assertThat(history()).isEqualTo(history);
    }

    @Test
    void immutableAssetFieldsSurviveReviewMetadataUpdateAndSeparateReplacement() {
        UUID id = tx().execute(status -> {
            createPolicy();
            return audio(oldResponseId, 15 * MIB, DEFAULT_LIMIT, clock.instant()).getId();
        });
        UUID replacement = tx().execute(status -> {
            var asset = assets.findById(id).orElseThrow();
            ReflectionTestUtils.setField(asset, "advisorResponse", entities.getReference(AdvisorResponse.class, currentResponseId));
            ReflectionTestUtils.setField(asset, "uploadPolicy", entities.getReference(AudioUploadPolicy.class,
                    UUID.fromString("4a7a4082-62b0-4b45-9664-d05324b3fb50")));
            ReflectionTestUtils.setField(asset, "storageKey", "must-not-replace.mp3");
            ReflectionTestUtils.setField(asset, "contentType", "audio/wav");
            ReflectionTestUtils.setField(asset, "byteSize", 1L);
            ReflectionTestUtils.setField(asset, "acceptedMaxBytes", 2L);
            ReflectionTestUtils.setField(asset, "durationMillis", 1L);
            ReflectionTestUtils.setField(asset, "contentSha256", "d".repeat(64));
            ReflectionTestUtils.setField(asset, "uploadedByAccount", entities.getReference(Account.class, updaterId));
            ReflectionTestUtils.setField(asset, "createdAt", clock.instant().minusSeconds(1));
            reviewFixture(asset, AudioAssetStatus.APPROVED, clock.instant().plusSeconds(2));
            return audio(currentResponseId, 1024, DEFAULT_LIMIT, clock.instant().plusSeconds(3)).getId();
        });
        tx().executeWithoutResult(status -> {
            var asset = assets.findById(id).orElseThrow();
            assertThat(asset.getAdvisorResponse().getId()).isEqualTo(oldResponseId);
            assertThat(asset.getUploadPolicy().getId()).isEqualTo(policyId);
            assertThat(asset.getStorageKey()).isEqualTo(id + ".mp3");
            assertThat(asset.getContentType()).isEqualTo("audio/mpeg");
            assertThat(asset.getByteSize()).isEqualTo(15 * MIB);
            assertThat(asset.getAcceptedMaxBytes()).isEqualTo(DEFAULT_LIMIT);
            assertThat(asset.getDurationMillis()).isEqualTo(180_001);
            assertThat(asset.getContentSha256()).isEqualTo("c".repeat(64));
            assertThat(asset.getUploadedByAccount().getId()).isEqualTo(creatorId);
            assertThat(asset.getCreatedAt()).isEqualTo(clock.instant());
            assertThat(asset.getStatus()).isEqualTo(AudioAssetStatus.APPROVED);
            assertThat(asset.getApprovedByAccount().getId()).isEqualTo(updaterId);
            assertThat(asset.getApprovedAt()).isEqualTo(clock.instant().plusSeconds(2));
            assertThat(asset.getUpdatedAt()).isEqualTo(clock.instant().plusSeconds(2));
            assertThat(asset.getRevision()).isEqualTo(1);
            var other = assets.findById(replacement).orElseThrow();
            assertThat(other.getStatus()).isEqualTo(AudioAssetStatus.DRAFT);
            assertThat(other.getAdvisorResponse().getId()).isEqualTo(currentResponseId);
            assertThat(other.getStorageKey()).isNotEqualTo(asset.getStorageKey());
            ReflectionTestUtils.setField(asset, "status", AudioAssetStatus.DISABLED);
            ReflectionTestUtils.setField(asset, "updatedAt", clock.instant().plusSeconds(4));
        });
        tx().executeWithoutResult(status -> {
            var asset = assets.findById(id).orElseThrow();
            assertThat(asset.getStatus()).isEqualTo(AudioAssetStatus.DISABLED);
            assertThat(asset.getApprovedByAccount().getId()).isEqualTo(updaterId);
            assertThat(asset.getApprovedAt()).isEqualTo(clock.instant().plusSeconds(2));
            assertThat(asset.getRevision()).isEqualTo(2);
        });
    }

    @Test
    void loweringPolicyPreservesAcceptedSnapshotAndCreationWhileEquivalentUpdateIsNoOp() {
        UUID id = tx().execute(status -> {
            createPolicy();
            return audio(oldResponseId, 15 * MIB, DEFAULT_LIMIT, clock.instant()).getId();
        });
        tx().executeWithoutResult(status -> {
            var policy = policies.lockCurrent().orElseThrow();
            policy.changeMaxUploadBytes(10 * MIB, entities.getReference(Account.class, updaterId), clock.instant().plusSeconds(1));
            ReflectionTestUtils.setField(policy, "createdByAccount", entities.getReference(Account.class, updaterId));
            ReflectionTestUtils.setField(policy, "createdAt", clock.instant().minusSeconds(1));
            ReflectionTestUtils.setField(policy, "policyKey", "IMMUTABLE");
        });
        tx().executeWithoutResult(status -> {
            var policy = policies.findCurrent().orElseThrow();
            assertThat(policy.getMaxUploadBytes()).isEqualTo(10 * MIB);
            assertThat(policy.getCreatedByAccount().getId()).isEqualTo(creatorId);
            assertThat(policy.getCreatedAt()).isEqualTo(clock.instant());
            assertThat(policy.getUpdatedByAccount().getId()).isEqualTo(updaterId);
            assertThat(policy.getUpdatedAt()).isEqualTo(clock.instant().plusSeconds(1));
            assertThat(policy.getRevision()).isEqualTo(1);
            var asset = assets.findById(id).orElseThrow();
            assertThat(asset.getByteSize()).isEqualTo(15 * MIB);
            assertThat(asset.getAcceptedMaxBytes()).isEqualTo(DEFAULT_LIMIT);
            assertThat(asset.getRevision()).isZero();
        });
        var before = snapshot();
        tx().executeWithoutResult(status -> policies.lockCurrent().orElseThrow().changeMaxUploadBytes(
                10 * MIB, entities.getReference(Account.class, creatorId), clock.instant().plusSeconds(2)));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void responseScopedPagesHaveStableTiesAndMissingLookupsDoNotCreateRows() {
        UUID missing = UUID.fromString("4a7a4082-62b0-4b45-9664-d05324b3fb50");
        var empty = snapshot();
        tx().executeWithoutResult(status -> {
            assertThat(policies.findCurrent()).isEmpty();
            assertThat(policies.lockCurrent()).isEmpty();
            assertThat(assets.findById(missing)).isEmpty();
            assertThat(assets.lockCurrent(missing)).isEmpty();
            assertThat(assets.findPage(oldResponseId, 0, 2).getTotalElements()).isZero();
        });
        assertThat(snapshot()).isEqualTo(empty);
        var ids = tx().execute(status -> {
            createPolicy();
            UUID first = audio(oldResponseId, 1024, DEFAULT_LIMIT, clock.instant()).getId();
            UUID second = audio(oldResponseId, 2048, DEFAULT_LIMIT, clock.instant()).getId();
            UUID newer = audio(oldResponseId, 3072, DEFAULT_LIMIT, clock.instant().plusSeconds(1)).getId();
            audio(currentResponseId, 4096, DEFAULT_LIMIT, clock.instant().plusSeconds(2));
            var ties = List.of(first, second).stream().sorted(Comparator.reverseOrder()).toList();
            return List.of(newer, ties.getFirst(), ties.getLast());
        });
        var before = snapshot();
        tx().executeWithoutResult(status -> {
            var page = assets.findPage(oldResponseId, 0, 2);
            assertThat(page.getTotalElements()).isEqualTo(3);
            assertThat(page.getContent()).extracting(AudioAsset::getId).containsExactly(ids.getFirst(), ids.get(1));
            assertThat(assets.findPage(oldResponseId, 1, 2).getContent()).extracting(AudioAsset::getId).containsExactly(ids.getLast());
            assertThat(assets.findPage(oldResponseId, 2, 2).getContent()).isEmpty();
            assertThat(assets.findPage(currentResponseId, 0, 2).getTotalElements()).isEqualTo(1);
            assertThat(assets.findPage(missing, 0, 2).getTotalElements()).isZero();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void flushedPolicyAndAudioWritesRollBackTogetherWithoutChangingHistory() {
        var before = snapshot();
        var history = history();
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            createPolicy();
            audio(oldResponseId, 1024, DEFAULT_LIMIT, clock.instant());
            assertThat(assets.findPage(oldResponseId, 0, 1).getTotalElements()).isEqualTo(1);
            throw new IllegalStateException("deliberate audio rollback");
        })).isInstanceOf(IllegalStateException.class).hasMessage("deliberate audio rollback");
        assertThat(snapshot()).isEqualTo(before);
        assertThat(history()).isEqualTo(history);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stalePolicyOrReviewCannotOverwriteCommittedWinner(boolean policy) {
        UUID assetId = tx().execute(status -> {
            createPolicy();
            return audio(oldResponseId, 1024, DEFAULT_LIMIT, clock.instant()).getId();
        });
        Class<?> type = policy ? AudioUploadPolicy.class : AudioAsset.class;
        UUID id = policy ? policyId : assetId;
        try (var first = entityManagers.createEntityManager(); var second = entityManagers.createEntityManager()) {
            first.getTransaction().begin(); second.getTransaction().begin();
            try {
                Object winner = first.find(type, id);
                Object stale = second.find(type, id);
                if (policy) {
                    ((AudioUploadPolicy) winner).changeMaxUploadBytes(10 * MIB,
                            first.getReference(Account.class, updaterId), clock.instant().plusSeconds(1));
                    ((AudioUploadPolicy) stale).changeMaxUploadBytes(30 * MIB,
                            second.getReference(Account.class, creatorId), clock.instant().plusSeconds(2));
                } else {
                    ReflectionTestUtils.setField(winner, "status", AudioAssetStatus.DISABLED);
                    ReflectionTestUtils.setField(stale, "status", AudioAssetStatus.DISABLED);
                    ReflectionTestUtils.setField(winner, "updatedAt", clock.instant().plusSeconds(1));
                    ReflectionTestUtils.setField(stale, "updatedAt", clock.instant().plusSeconds(2));
                }
                first.getTransaction().commit();
                var committed = snapshot();
                assertThatThrownBy(second::flush).isInstanceOf(OptimisticLockException.class);
                second.getTransaction().rollback();
                assertThat(snapshot()).isEqualTo(committed);
            } finally {
                if (first.getTransaction().isActive()) first.getTransaction().rollback();
                if (second.getTransaction().isActive()) second.getTransaction().rollback();
            }
        }
        tx().executeWithoutResult(status -> {
            if (policy) {
                var stored = policies.findCurrent().orElseThrow();
                assertThat(stored.getMaxUploadBytes()).isEqualTo(10 * MIB);
                assertThat(stored.getUpdatedByAccount().getId()).isEqualTo(updaterId);
                assertThat(stored.getRevision()).isEqualTo(1);
            } else {
                var stored = assets.findById(id).orElseThrow();
                assertThat(stored.getStatus()).isEqualTo(AudioAssetStatus.DISABLED);
                assertThat(stored.getUpdatedAt()).isEqualTo(clock.instant().plusSeconds(1));
                assertThat(stored.getRevision()).isEqualTo(1);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void writeLockRefreshesAlreadyManagedPolicyOrAsset(boolean policy) {
        UUID assetId = tx().execute(status -> {
            createPolicy();
            return audio(oldResponseId, 1024, DEFAULT_LIMIT, clock.instant()).getId();
        });
        tx().executeWithoutResult(status -> {
            Object stale = policy ? policies.findCurrent().orElseThrow() : assets.findById(assetId).orElseThrow();
            try (var writer = entityManagers.createEntityManager()) {
                writer.getTransaction().begin();
                try {
                    if (policy) {
                        writer.find(AudioUploadPolicy.class, policyId).changeMaxUploadBytes(10 * MIB,
                                writer.getReference(Account.class, updaterId), clock.instant().plusSeconds(1));
                    } else {
                        var updated = writer.find(AudioAsset.class, assetId);
                        ReflectionTestUtils.setField(updated, "status", AudioAssetStatus.DISABLED);
                        ReflectionTestUtils.setField(updated, "updatedAt", clock.instant().plusSeconds(1));
                    }
                    writer.getTransaction().commit();
                } finally {
                    if (writer.getTransaction().isActive()) writer.getTransaction().rollback();
                }
            }
            if (policy) {
                assertThat(((AudioUploadPolicy) stale).getMaxUploadBytes()).isEqualTo(DEFAULT_LIMIT);
                var current = policies.lockCurrent().orElseThrow();
                assertThat(current).isSameAs(stale);
                assertThat(current.getMaxUploadBytes()).isEqualTo(10 * MIB);
                assertThat(current.getUpdatedByAccount().getId()).isEqualTo(updaterId);
                assertThat(current.getRevision()).isEqualTo(1);
            } else {
                assertThat(((AudioAsset) stale).getStatus()).isEqualTo(AudioAssetStatus.DRAFT);
                var current = assets.lockCurrent(assetId).orElseThrow();
                assertThat(current).isSameAs(stale);
                assertThat(current.getStatus()).isEqualTo(AudioAssetStatus.DISABLED);
                assertThat(current.getUpdatedAt()).isEqualTo(clock.instant().plusSeconds(1));
                assertThat(current.getRevision()).isEqualTo(1);
            }
            assertThat(entities.getLockMode(stale)).isEqualTo(LockModeType.PESSIMISTIC_WRITE);
        });
    }

    @Test
    void competingPolicyUpdateWaitsAndRefreshesTheCommittedLimit() throws Exception {
        tx().executeWithoutResult(status -> createPolicy());
        var executor = Executors.newSingleThreadExecutor();
        try {
            var waiting = tx().execute(status -> {
                var locked = policies.lockCurrent().orElseThrow();
                locked.changeMaxUploadBytes(10 * MIB, entities.getReference(Account.class, updaterId), clock.instant().plusSeconds(1));
                entities.flush();
                var contender = executor.submit(() -> tx().execute(other -> {
                    var current = policies.lockCurrent().orElseThrow();
                    long previousLimit = current.getMaxUploadBytes();
                    long previousRevision = current.getRevision();
                    current.changeMaxUploadBytes(30 * MIB, entities.getReference(Account.class, creatorId), clock.instant().plusSeconds(2));
                    entities.flush();
                    return List.of(previousLimit, previousRevision, current.getRevision());
                }));
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                                .isGreaterThanOrEqualTo(1));
                assertThat(contender.isDone()).isFalse();
                return contender;
            });
            assertThat(waiting.get(5, TimeUnit.SECONDS)).containsExactly(10 * MIB, 1L, 2L);
            tx().executeWithoutResult(status -> {
                var stored = policies.findCurrent().orElseThrow();
                assertThat(stored.getMaxUploadBytes()).isEqualTo(30 * MIB);
                assertThat(stored.getUpdatedByAccount().getId()).isEqualTo(creatorId);
                assertThat(stored.getUpdatedAt()).isEqualTo(clock.instant().plusSeconds(2));
                assertThat(stored.getRevision()).isEqualTo(2);
            });
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private AudioUploadPolicy createPolicy() {
        var policy = new AudioUploadPolicy(DEFAULT_LIMIT, entities.getReference(Account.class, creatorId), clock.instant());
        policyId = policy.getId();
        return policies.saveAndFlush(policy);
    }

    private AudioAsset audio(UUID responseId, long bytes, long limit, Instant now) {
        return assets.saveAndFlush(new AudioAsset(entities.getReference(AdvisorResponse.class, responseId),
                entities.getReference(AudioUploadPolicy.class, policyId), bytes, limit, 180_001, "c".repeat(64),
                entities.getReference(Account.class, creatorId), now));
    }

    private void reviewFixture(AudioAsset asset, AudioAssetStatus status, Instant now) {
        ReflectionTestUtils.setField(asset, "status", status);
        ReflectionTestUtils.setField(asset, "approvedByAccount", entities.getReference(Account.class, updaterId));
        ReflectionTestUtils.setField(asset, "approvedAt", now);
        ReflectionTestUtils.setField(asset, "updatedAt", now);
    }

    private List<Map<String, Object>> history() {
        return jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }
}
