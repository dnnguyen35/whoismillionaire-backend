package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.request.AdvisorContentRequest;
import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.response.AdvisorContentResponse;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdvisorContentIntegrationTest extends AuthenticationHttpSupport {
    @Autowired private AdminBootstrapService bootstrap;
    @Autowired private AdvisorContentService content;
    @Autowired private AdvisorAdministrationService administration;
    @Autowired private AdvisorResponseRepository responses;
    private Long categoryId;
    private Long subcategoryId;
    private Long questionId;
    private UUID oldVersionId;
    private UUID currentVersionId;
    private UUID advisorId;

    @BeforeEach
    void committedCatalog() {
        tx().executeWithoutResult(status -> {
            var category = new Category("F29_4_CONTENT");
            entities.persist(category); categoryId = category.getId();
            var subcategory = new Subcategory(category, "SUBCATEGORY");
            entities.persist(subcategory); subcategoryId = subcategory.getId();
            var question = new Question("F29_4_CONTENT", NOW);
            entities.persist(question); questionId = question.getId();
            var data = new QuestionImportRequest("F29_4_CONTENT", 1, 1, "CATEGORY", "SUBCATEGORY", "VN",
                    "Saved wording", Map.of("A", "First", "B", "Second", "C", "Third", "D", "Fourth"),
                    "A", "Explanation", "f29_4_content");
            var old = new QuestionVersion(question, category, subcategory, data, "a".repeat(64), NOW);
            entities.persist(old); oldVersionId = old.getId();
            question.nextVersion(NOW.plusSeconds(1));
            var current = new QuestionVersion(question, category, subcategory, data, "b".repeat(64), NOW.plusSeconds(1));
            entities.persist(current); currentVersionId = current.getId();
            var advisor = new Advisor("Content character", NOW);
            entities.persist(advisor); advisorId = advisor.getId();
        });
    }


    @AfterEach
    void removeOwnedContentAndCatalog() {
        SecurityContextHolder.clearContext();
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
    }

    private PlayerPrincipal admin() throws Exception {
        bootstrap.bootstrap("content-root@example.test", PASSWORD, "Administrator");
        var login = mvc.perform(authPost("/api/auth/login", json.writeValueAsString(Map.of(
                "email", "content-root@example.test", "password", PASSWORD)))).andExpect(status().isOk()).andReturn();
        var jwt = decoder.decode(data(login).get("accessToken").asString());
        var authentication = new PlayerPrincipalConverter(Clock.fixed(NOW, ZoneOffset.UTC)).convert(jwt);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal) authentication.getPrincipal();
    }


    private AdvisorContentResponse draft(PlayerPrincipal actor, UUID version, AdvisorResponseRole role, String option, String text) {
        return content.createDraft(actor, new AdvisorContentRequest(advisorId, version, role, option, text));
    }

    private List<UUID> eligible(UUID version, AdvisorResponseRole role, String option) {
        return tx().execute(status -> responses.findEligible(version, role, option, PageRequest.of(0, 100))
                .stream().map(AdvisorResponse::getId).toList());
    }

    @Test
    void explicitReviewPreservesHistoricalWrongSuggestionAndExactEligibilityUntilDisabled() throws Exception {
        var actor = admin();
        var draft = draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "  Tôi chọn B.\nSaved historical advice.  ");
        assertThat(draft.status()).isEqualTo(AdvisorResponseStatus.DRAFT);
        assertThat(draft.contentText()).isEqualTo("Tôi chọn B.\nSaved historical advice.");
        assertThat(draft.responseId().version()).isEqualTo(7);
        assertThat(draft.responseId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(draft.approvedAt()).isNull();
        assertThat(draft.approvedByAccountId()).isNull();
        assertThat(eligible(oldVersionId, draft.role(), "B")).isEmpty();
        var approved = content.approve(actor, draft.responseId(), 0L);
        assertThat(approved.revision()).isEqualTo(1);
        assertThat(approved.status()).isEqualTo(AdvisorResponseStatus.APPROVED);
        assertThat(approved.approvedAt()).isEqualTo(NOW);
        assertThat(approved.approvedByAccountId()).isEqualTo(actor.accountId());
        assertThat(approved.questionVersionId()).isEqualTo(oldVersionId);
        assertThat(approved.contentText()).isEqualTo(draft.contentText());
        assertThat(eligible(oldVersionId, draft.role(), "B")).containsExactly(draft.responseId());
        assertThat(eligible(currentVersionId, draft.role(), "B")).isEmpty();
        assertThat(eligible(oldVersionId, AdvisorResponseRole.ASK_EXPERTS, "B")).isEmpty();
        assertThat(eligible(oldVersionId, draft.role(), "A")).isEmpty();
        var before = snapshot();
        assertThat(content.approve(actor, draft.responseId(), 1L)).isEqualTo(approved);
        assertThat(content.get(actor, draft.responseId())).isEqualTo(approved);
        assertThat(snapshot()).isEqualTo(before);
        administration.changeEnabled(actor, advisorId, false, 0L);
        assertThat(eligible(oldVersionId, draft.role(), "B")).isEmpty();
        assertThat(content.get(actor, draft.responseId())).isEqualTo(approved);
        administration.changeEnabled(actor, advisorId, true, 1L);
        assertThat(eligible(oldVersionId, draft.role(), "B")).containsExactly(draft.responseId());
        var disabled = content.disable(actor, draft.responseId(), 1L);
        assertThat(disabled.status()).isEqualTo(AdvisorResponseStatus.DISABLED);
        assertThat(disabled.revision()).isEqualTo(2);
        assertThat(disabled.approvedByAccountId()).isEqualTo(actor.accountId());
        assertThat(disabled.approvedAt()).isEqualTo(approved.approvedAt());
        assertThat(disabled.contentText()).isEqualTo(draft.contentText());
        assertThat(eligible(oldVersionId, draft.role(), "B")).isEmpty();
        var audits = jdbc.queryForList("SELECT * FROM admin_audit_logs WHERE action LIKE 'ADVISOR_CONTENT_%'");
        assertThat(audits).hasSize(3).allSatisfy(audit -> {
            assertThat(audit.get("TARGET_ID")).isEqualTo(draft.responseId().toString());
            assertThat(audit.get("ACTOR_ID")).isEqualTo(actor.playerId().toString());
            assertThat(((UUID) audit.get("ID")).version()).isEqualTo(7);
            assertThat(((OffsetDateTime) audit.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
            assertThat(audit.get("SUMMARY")).isIn("Created advisor response draft", "Approved advisor response", "Disabled advisor response");
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions", Integer.class)).isZero();
    }

    @Test
    void unreviewedDisableRetainsNullApprovalAndCannotBeReapprovedOrChangedWithStaleRevision() throws Exception {
        var actor = admin();
        var draft = draft(actor, oldVersionId, AdvisorResponseRole.ASK_EXPERTS, "D", "Expert suggests D");
        var disabled = content.disable(actor, draft.responseId(), 0L);
        assertThat(disabled.approvedAt()).isNull();
        assertThat(disabled.approvedByAccountId()).isNull();
        assertThat(disabled.status()).isEqualTo(AdvisorResponseStatus.DISABLED);
        var before = snapshot();
        assertThat(content.disable(actor, draft.responseId(), 1L)).isEqualTo(disabled);
        assertThatThrownBy(() -> content.approve(actor, draft.responseId(), 1L)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ADVISOR_CONTENT_STATE_CONFLICT));
        assertThatThrownBy(() -> content.disable(actor, draft.responseId(), 0L)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION));
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void replacementCreatesSeparateDraftAndStableAdvisorPagesPreservePublishedContent() throws Exception {
        var actor = admin();
        var first = draft(actor, oldVersionId, AdvisorResponseRole.ASK_EXPERTS, "C", "Original expert C");
        var original = content.approve(actor, first.responseId(), 0L);
        var replacement = draft(actor, oldVersionId, AdvisorResponseRole.ASK_EXPERTS, "C", "Replacement expert C");
        var current = draft(actor, currentVersionId, AdvisorResponseRole.ASK_EXPERTS, "D", "Current wording D");
        assertThat(replacement.responseId()).isNotEqualTo(first.responseId());
        assertThat(replacement.status()).isEqualTo(AdvisorResponseStatus.DRAFT);
        assertThat(content.get(actor, first.responseId())).isEqualTo(original);
        assertThat(eligible(oldVersionId, AdvisorResponseRole.ASK_EXPERTS, "C")).containsExactly(first.responseId());
        var expected = jdbc.queryForList("SELECT id FROM advisor_responses WHERE advisor_id=? ORDER BY created_at DESC,id DESC", UUID.class, advisorId);
        var before = snapshot();
        var actual = List.of(content.list(actor, advisorId, 0, 1).content().getFirst().responseId(),
                content.list(actor, advisorId, 1, 1).content().getFirst().responseId(),
                content.list(actor, advisorId, 2, 1).content().getFirst().responseId());
        assertThat(actual).isEqualTo(expected).contains(first.responseId(), replacement.responseId(), current.responseId());
        assertThat(content.list(actor, advisorId, 0, 1).totalElements()).isEqualTo(3);
        assertThat(content.list(actor, advisorId, 3, 1).content()).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test
    void allContentMethodsRequireAdminAuthority() throws Exception {
        var actor = admin();
        var draft = draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Advice B");
        var calls = commands(actor, draft.responseId()); var before = snapshot();
        SecurityContextHolder.clearContext();
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOf(AuthenticationCredentialsNotFoundException.class));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOf(AccessDeniedException.class));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"locked", "revoked"})
    void currentAdminChecksProtectEveryContentReadAndMutation(String scenario) throws Exception {
        var actor = admin(); var draft = draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Advice B");
        if (scenario.equals("locked")) jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?", actor.accountId());
        else jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?", actor.authSessionId());
        var before = snapshot();
        commands(actor, draft.responseId()).forEach(call -> assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN)));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "approve", "disable"})
    void auditFailureRollsBackContentOrReviewAndOriginalApproval(String operation) throws Exception {
        var actor = admin();
        var draft = operation.equals("create") ? null : draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Advice B");
        if (operation.equals("disable")) content.approve(actor, draft.responseId(), 0L);
        String action = "ADVISOR_CONTENT_" + switch (operation) { case "create" -> "CREATED"; case "approve" -> "APPROVED"; default -> "DISABLED"; };
        var before = snapshot();
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_content_audit_test CHECK (action <> '" + action + "')");
        try {
            assertThatThrownBy(() -> {
                switch (operation) {
                    case "create" -> draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Must roll back");
                    case "approve" -> content.approve(actor, draft.responseId(), 0L);
                    case "disable" -> content.disable(actor, draft.responseId(), 1L);
                    default -> throw new AssertionError(operation);
                }
            }).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_content_audit_test"); }
    }

    @Test
    void reviewRefreshAfterObservedLockWaitRejectsStaleManagedDraft() throws Exception {
        var actor = admin(); var target = draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Advice B");
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var executor = Executors.newSingleThreadExecutor();
        var contender = new AtomicReference<Future<AppException>>();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var held = entities.find(AdvisorResponse.class, target.responseId(), LockModeType.PESSIMISTIC_WRITE);
                held.disable(NOW);
                entities.flush();
                contender.set(executor.submit(() -> {
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    try {
                        return catchThrowableOfType(AppException.class, () -> new TransactionTemplate(transactions).executeWithoutResult(inner -> {
                            var stale = entities.find(AdvisorResponse.class, target.responseId());
                            assertThat(stale.getStatus()).isEqualTo(AdvisorResponseStatus.DRAFT);
                            assertThat(stale.getRevision()).isZero();
                            content.approve(actor, target.responseId(), 0L);
                        }));
                    } finally { SecurityContextHolder.clearContext(); }
                }));
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10))
                        .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL", Integer.class))
                                .isGreaterThanOrEqualTo(1));
            });
            assertThat(contender.get().get(5, TimeUnit.SECONDS).getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
            var stored = content.get(actor, target.responseId());
            assertThat(stored.status()).isEqualTo(AdvisorResponseStatus.DISABLED);
            assertThat(stored.approvedAt()).isNull();
            assertThat(stored.approvedByAccountId()).isNull();
            assertThat(stored.revision()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit_logs WHERE action='ADVISOR_CONTENT_APPROVED'", Integer.class)).isZero();
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private List<Runnable> commands(PlayerPrincipal actor, UUID responseId) {
        return List.of(() -> draft(actor, oldVersionId, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Other"),
                () -> content.get(actor, responseId), () -> content.list(actor, advisorId, 0, 20),
                () -> content.approve(actor, responseId, 0L), () -> content.disable(actor, responseId, 0L));
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }
}
