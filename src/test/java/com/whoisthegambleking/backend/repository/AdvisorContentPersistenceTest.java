package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real ORM boundaries; administrator authorization and review transitions wait for F29.3/F29.4. */
class AdvisorContentPersistenceTest extends AuthenticationHttpSupport {
    @Autowired private AdvisorRepository advisors;
    @Autowired private AdvisorResponseRepository responses;
    @Autowired private EntityManagerFactory entityManagers;
    private final List<UUID> advisorIds = new ArrayList<>();
    private Long categoryId;
    private Long subcategoryId;
    private Long questionId;
    private UUID oldVersionId;
    private UUID currentVersionId;
    private UUID approverId;

    @BeforeEach
    void committedCatalog() {
        tx().executeWithoutResult(status -> {
            var category = new Category("F29_2_PERSIST");
            entities.persist(category); categoryId = category.getId();
            var subcategory = new Subcategory(category, "SUBCATEGORY");
            entities.persist(subcategory); subcategoryId = subcategory.getId();
            var question = new Question("F29_2_PERSIST", NOW);
            entities.persist(question); questionId = question.getId();
            var data = new QuestionImportRequest("F29_2_PERSIST", 1, 1, "CATEGORY", "SUBCATEGORY", "VN",
                    "Saved wording", Map.of("A", "First", "B", "Second", "C", "Third", "D", "Fourth"),
                    "A", "Explanation", "f29_2_persist");
            var old = new QuestionVersion(question, category, subcategory, data, "a".repeat(64), NOW);
            entities.persist(old); oldVersionId = old.getId();
            question.nextVersion(NOW.plusSeconds(1));
            var current = new QuestionVersion(question, category, subcategory, data, "b".repeat(64), NOW.plusSeconds(1));
            entities.persist(current); currentVersionId = current.getId();
            var admin = new Account("f29-2@example.test", "fixture-hash", AccountRole.ADMIN, NOW);
            entities.persist(admin); approverId = admin.getId();
        });
    }

    @AfterEach
    void removeOnlyOwnedFixtures() {
        for (UUID id : advisorIds) {
            jdbc.update("DELETE FROM advisor_responses WHERE advisor_id=?", id);
            jdbc.update("DELETE FROM advisors WHERE id=?", id);
        }
        if (questionId != null) {
            jdbc.update("DELETE FROM question_versions WHERE question_id=?", questionId);
            jdbc.update("DELETE FROM questions WHERE id=?", questionId);
        }
        if (subcategoryId != null) jdbc.update("DELETE FROM subcategories WHERE id=?", subcategoryId);
        if (categoryId != null) jdbc.update("DELETE FROM categories WHERE id=?", categoryId);
        if (approverId != null) jdbc.update("DELETE FROM accounts WHERE id=?", approverId);
    }

    @Test
    void committedDraftReloadPreservesClockUuidAndHistoricalLazyBindings() {
        Instant created = NOW.plusMillis(123);
        UUID id = tx().execute(status -> {
            var advisor = advisor();
            var response = new AdvisorResponse(advisor, entities.getReference(QuestionVersion.class, oldVersionId),
                    AdvisorResponseRole.PHONE_A_FRIEND, "B", "Tôi chọn B.\nLời tư vấn đã lưu.", created);
            responses.saveAndFlush(response);
            assertThat(response.getId().version()).isEqualTo(7);
            assertThat(response.getId().getMostSignificantBits() >>> 16).isEqualTo(created.toEpochMilli());
            assertThat(advisor.getId().version()).isEqualTo(7);
            assertThat(advisor.getId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
            return response.getId();
        });
        tx().executeWithoutResult(status -> {
            var stored = responses.findById(id).orElseThrow();
            assertThat(stored.getContentText()).isEqualTo("Tôi chọn B.\nLời tư vấn đã lưu.");
            assertThat(stored.getCreatedAt()).isEqualTo(created);
            assertThat(stored.getUpdatedAt()).isEqualTo(created);
            assertThat(stored.getRevision()).isZero();
            assertThat(stored.getStatus()).isEqualTo(AdvisorResponseStatus.DRAFT);
            assertThat(stored.getApprovedAt()).isNull();
            assertThat(stored.getApprovedByAccount()).isNull();
            assertThat(stored.getRole()).isEqualTo(AdvisorResponseRole.PHONE_A_FRIEND);
            assertThat(stored.getSuggestedOption()).isEqualTo("B");
            assertThat(Hibernate.isInitialized(stored.getAdvisor())).isFalse();
            assertThat(Hibernate.isInitialized(stored.getQuestionVersion())).isFalse();
            assertThat(stored.getAdvisor().getId()).isEqualTo(advisorIds.getFirst());
            assertThat(stored.getQuestionVersion().getId()).isEqualTo(oldVersionId);
            assertThat(Hibernate.isInitialized(stored.getQuestionVersion())).isFalse();
            var character = stored.getAdvisor();
            assertThat(character.getDisplayName()).isEqualTo("Nhân vật tư vấn");
            assertThat(character.isEnabled()).isTrue();
            assertThat(character.getCreatedAt()).isEqualTo(NOW);
            assertThat(character.getUpdatedAt()).isEqualTo(NOW);
            assertThat(character.getRevision()).isZero();
        });
    }

    @Test
    void eligibilityUsesExactHistoricalVersionRoleOptionApprovalAndEnabledAdvisorWithStablePages() {
        List<UUID> eligible = tx().execute(status -> {
            var enabled = advisor();
            var disabled = advisor();
            ReflectionTestUtils.setField(disabled, "enabled", false);
            var first = response(enabled, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.APPROVED);
            var second = response(enabled, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.APPROVED);
            response(enabled, currentVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.APPROVED);
            response(enabled, oldVersionId, AdvisorResponseRole.ASK_EXPERTS, "B", AdvisorResponseStatus.APPROVED);
            response(enabled, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "A", AdvisorResponseStatus.APPROVED);
            response(enabled, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.DRAFT);
            response(enabled, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.DISABLED);
            response(disabled, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.APPROVED);
            return List.of(first.getId(), second.getId());
        });
        var before = snapshot();
        tx().executeWithoutResult(status -> {
            var all = responses.findEligible(oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", PageRequest.of(0, 10));
            assertThat(all).extracting(AdvisorResponse::getId).containsExactlyInAnyOrderElementsOf(eligible);
            var first = responses.findEligible(oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", PageRequest.of(0, 1));
            var second = responses.findEligible(oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", PageRequest.of(1, 1));
            assertThat(first).containsExactly(all.getFirst());
            assertThat(second).containsExactly(all.get(1));
            assertThat(responses.findEligible(oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", PageRequest.of(2, 1))).isEmpty();
            assertThat(responses.findEligible(oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "D", PageRequest.of(0, 10))).isEmpty();
            var stored = all.getFirst();
            assertThat(stored.getQuestionVersion().getVersion()).isEqualTo(1);
            assertThat(stored.getQuestionVersion().getQuestion().getCurrentVersion()).isEqualTo(2);
            assertThat(stored.getQuestionVersion().getCorrectAnswer()).isEqualTo("A");
            assertThat(stored.getApprovedAt()).isEqualTo(NOW.plusSeconds(2));
            assertThat(Hibernate.isInitialized(stored.getApprovedByAccount())).isFalse();
            assertThat(stored.getApprovedByAccount().getId()).isEqualTo(approverId);
            assertThat(Hibernate.isInitialized(stored.getApprovedByAccount())).isFalse();
        });
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void immutableContentAndBindingsSurviveMetadataUpdateAndSeparateReplacement() {
        UUID id = tx().execute(status -> response(advisor(), oldVersionId,
                AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.APPROVED).getId());
        UUID replacement = tx().execute(status -> {
            var stored = responses.findById(id).orElseThrow();
            var other = advisor();
            ReflectionTestUtils.setField(stored, "advisor", other);
            ReflectionTestUtils.setField(stored, "questionVersion", entities.getReference(QuestionVersion.class, currentVersionId));
            ReflectionTestUtils.setField(stored, "role", AdvisorResponseRole.ASK_EXPERTS);
            ReflectionTestUtils.setField(stored, "suggestedOption", "D");
            ReflectionTestUtils.setField(stored, "contentText", "Changed text must not overwrite history");
            ReflectionTestUtils.setField(stored, "createdAt", NOW.minusSeconds(1));
            ReflectionTestUtils.setField(stored, "status", AdvisorResponseStatus.DISABLED);
            ReflectionTestUtils.setField(stored, "updatedAt", NOW.plusSeconds(3));
            return response(other, currentVersionId, AdvisorResponseRole.ASK_EXPERTS, "D", AdvisorResponseStatus.DRAFT).getId();
        });
        tx().executeWithoutResult(status -> {
            var stored = responses.findById(id).orElseThrow();
            assertThat(stored.getAdvisor().getId()).isEqualTo(advisorIds.getFirst());
            assertThat(stored.getQuestionVersion().getId()).isEqualTo(oldVersionId);
            assertThat(stored.getRole()).isEqualTo(AdvisorResponseRole.PHONE_A_FRIEND);
            assertThat(stored.getSuggestedOption()).isEqualTo("B");
            assertThat(stored.getContentText()).isEqualTo("Saved advice B");
            assertThat(stored.getCreatedAt()).isEqualTo(NOW);
            assertThat(stored.getStatus()).isEqualTo(AdvisorResponseStatus.DISABLED);
            assertThat(stored.getApprovedAt()).isEqualTo(NOW.plusSeconds(2));
            assertThat(stored.getApprovedByAccount().getId()).isEqualTo(approverId);
            assertThat(stored.getUpdatedAt()).isEqualTo(NOW.plusSeconds(3));
            assertThat(stored.getRevision()).isEqualTo(1);
            assertThat(responses.findById(replacement).orElseThrow().getStatus()).isEqualTo(AdvisorResponseStatus.DRAFT);
            assertThat(replacement).isNotEqualTo(id);
            assertThat(responses.findEligible(oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", PageRequest.of(0, 10))).isEmpty();
        });
    }

    @Test
    void flushedAdvisorAndResponseWritesRollBackTogether() {
        var before = snapshot();
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            response(advisor(), oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.DRAFT);
            responses.flush();
            assertThat(responses.count()).isEqualTo(1);
            throw new IllegalStateException("deliberate content rollback");
        })).isInstanceOf(IllegalStateException.class).hasMessage("deliberate content rollback");
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleMetadataWriteCannotOverwriteCommittedWinner(boolean character) {
        UUID responseId = tx().execute(status -> response(advisor(), oldVersionId,
                AdvisorResponseRole.PHONE_A_FRIEND, "B", AdvisorResponseStatus.DRAFT).getId());
        Class<?> type = character ? Advisor.class : AdvisorResponse.class;
        UUID id = character ? advisorIds.getFirst() : responseId;
        try (var first = entityManagers.createEntityManager(); var second = entityManagers.createEntityManager()) {
            first.getTransaction().begin(); second.getTransaction().begin();
            try {
                Object winner = first.find(type, id);
                Object stale = second.find(type, id);
                if (character) {
                    ReflectionTestUtils.setField(winner, "enabled", false);
                    ReflectionTestUtils.setField(stale, "displayName", "Stale name");
                } else {
                    ReflectionTestUtils.setField(winner, "status", AdvisorResponseStatus.DISABLED);
                    ReflectionTestUtils.setField(stale, "status", AdvisorResponseStatus.DISABLED);
                }
                ReflectionTestUtils.setField(winner, "updatedAt", NOW.plusSeconds(3));
                ReflectionTestUtils.setField(stale, "updatedAt", NOW.plusSeconds(4));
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
            if (character) {
                var stored = advisors.findById(id).orElseThrow();
                assertThat(stored.isEnabled()).isFalse();
                assertThat(stored.getDisplayName()).isEqualTo("Nhân vật tư vấn");
                assertThat(stored.getRevision()).isEqualTo(1);
            } else {
                var stored = responses.findById(id).orElseThrow();
                assertThat(stored.getStatus()).isEqualTo(AdvisorResponseStatus.DISABLED);
                assertThat(stored.getRevision()).isEqualTo(1);
                assertThat(stored.getUpdatedAt()).isEqualTo(NOW.plusSeconds(3));
            }
        });
    }

    private Advisor advisor() {
        var advisor = new Advisor("Nhân vật tư vấn", NOW);
        advisorIds.add(advisor.getId());
        return advisors.saveAndFlush(advisor);
    }

    private AdvisorResponse response(Advisor advisor, UUID version, AdvisorResponseRole role,
                                     String option, AdvisorResponseStatus status) {
        var response = new AdvisorResponse(advisor, entities.getReference(QuestionVersion.class, version),
                role, option, "Saved advice " + option, NOW);
        // Test fixture only. Production approval/disable authorization is F29.4.
        ReflectionTestUtils.setField(response, "status", status);
        if (status != AdvisorResponseStatus.DRAFT) {
            ReflectionTestUtils.setField(response, "approvedByAccount", entities.getReference(Account.class, approverId));
            ReflectionTestUtils.setField(response, "approvedAt", NOW.plusSeconds(2));
            ReflectionTestUtils.setField(response, "updatedAt", NOW.plusSeconds(2));
        }
        return responses.saveAndFlush(response);
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }
}
