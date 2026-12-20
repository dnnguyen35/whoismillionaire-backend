package com.whoisthegambleking.backend.service;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.dto.request.AdvisorContentRequest;
import com.whoisthegambleking.backend.enums.AdvisorResponseRole;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import org.springframework.beans.BeanUtils;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdvisorContentMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdvisorContentServiceTest {
    @Mock private LoginIdentityRepository identities;
    @Mock private RefreshTokenRepository sessions;
    @Mock private AdvisorRepository advisors;
    @Mock private AdvisorResponseRepository responses;
    @Mock private QuestionVersionRepository versions;
    @Mock private AdminAuditLogRepository audits;
    private final AdvisorContentMapper mapper = Mappers.getMapper(AdvisorContentMapper.class);
    private final Instant now = Instant.parse("2026-12-08T04:00:00Z");
    private final Account actor = new Account("root@example.test", "fixture-hash", AccountRole.ADMIN, now.minusSeconds(60));
    private final Player player = new Player("Administrator", AvatarCode.AVATAR_01, now.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, now.minusSeconds(60), now.plusSeconds(600));

    private final Advisor advisor = new Advisor("Advisor", now.minusSeconds(10));
    private final QuestionVersion version = BeanUtils.instantiateClass(QuestionVersion.class);

    private AdvisorContentRequest request() {
        return new AdvisorContentRequest(advisor.getId(), version.getId(), AdvisorResponseRole.PHONE_A_FRIEND, "B", "  Advice B  ");
    }

    private AdvisorResponse draft() {
        return new AdvisorResponse(advisor, version, AdvisorResponseRole.PHONE_A_FRIEND, "B", "Advice B", now.minusSeconds(10));
    }

    private PlayerPrincipal principal() {
        return new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, actor.getId(), family.getId(), AccountRole.ADMIN);
    }

    private AdvisorContentService service() {
        return new AdvisorContentService(identities, sessions, advisors, responses, versions, audits, mapper, Clock.fixed(now, ZoneOffset.UTC));
    }

    @BeforeEach
    void currentAdmin() {
        ReflectionTestUtils.setField(version, "id", UuidCreator.getTimeOrderedEpoch(now.minusSeconds(20)));
        player.linkAccount(actor, now.minusSeconds(60));
        lenient().when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.of(player));
        lenient().when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.of(actor));
        lenient().when(sessions.findFamilyIds(player.getId())).thenReturn(List.of(family.getId()));
        lenient().when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
    }


    @Test
    void createsOnlyDraftAndMapsExactBindingsAndSafeAudit() {
        when(advisors.findById(advisor.getId())).thenReturn(Optional.of(advisor));
        when(versions.findById(version.getId())).thenReturn(Optional.of(version));
        when(responses.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        var result = service().createDraft(principal(), request());
        assertThat(result.status()).isEqualTo(AdvisorResponseStatus.DRAFT);
        assertThat(result.responseId().version()).isEqualTo(7);
        assertThat(result.responseId().getMostSignificantBits() >>> 16).isEqualTo(now.toEpochMilli());
        assertThat(result.advisorId()).isEqualTo(advisor.getId());
        assertThat(result.questionVersionId()).isEqualTo(version.getId());
        assertThat(result.role()).isEqualTo(AdvisorResponseRole.PHONE_A_FRIEND);
        assertThat(result.suggestedOption()).isEqualTo("B");
        assertThat(result.contentText()).isEqualTo("Advice B");
        assertThat(result.approvedByAccountId()).isNull();
        assertThat(result.approvedAt()).isNull();
        assertThat(result.createdAt()).isEqualTo(now);
        assertThat(result.updatedAt()).isEqualTo(now);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class);
        verify(audits).save(captured.capture());
        assertAudit(captured.getValue(), "ADVISOR_CONTENT_CREATED", result.responseId(), "Created advisor response draft");
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "advisor", "version", "role", "option-null", "option-invalid", "text-null", "text-blank", "text-long"})
    void malformedDraftFailsBeforeContentOrBankQuery(String scenario) {
        var input = scenario.equals("null") ? null : new AdvisorContentRequest(
                scenario.equals("advisor") ? null : advisor.getId(), scenario.equals("version") ? null : version.getId(),
                scenario.equals("role") ? null : AdvisorResponseRole.PHONE_A_FRIEND,
                scenario.equals("option-null") ? null : scenario.equals("option-invalid") ? "b" : "B",
                scenario.equals("text-null") ? null : scenario.equals("text-blank") ? "  " : scenario.equals("text-long") ? "x".repeat(4001) : "Advice");
        var error = catchThrowableOfType(AppException.class, () -> service().createDraft(principal(), input));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(advisors, versions, responses, audits);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingAdvisorOrExactVersionCannotCreateDraft(boolean missingVersion) {
        when(advisors.findById(advisor.getId())).thenReturn(missingVersion ? Optional.of(advisor) : Optional.empty());
        if (missingVersion) when(versions.findById(version.getId())).thenReturn(Optional.empty());
        var error = catchThrowableOfType(AppException.class, () -> service().createDraft(principal(), request()));
        assertThat(error.getErrorCode()).isEqualTo(missingVersion ? ErrorCode.QUESTION_VERSION_NOT_FOUND : ErrorCode.ADVISOR_NOT_FOUND);
        verifyNoInteractions(responses, audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"anonymous", "guest", "missing-player", "unlinked-player", "different-account",
            "missing-account", "locked", "demoted", "foreign-family", "missing-family", "guest-family", "revoked", "expired"})
    void ineligibleActorCannotCreateContentOrAudit(String scenario) {
        var principal = principal();
        switch (scenario) {
            case "anonymous" -> principal = null;
            case "guest" -> principal = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), AccountRole.PLAYER);
            case "missing-player" -> when(identities.lockCurrentPlayer(player.getId())).thenReturn(Optional.empty());
            case "unlinked-player" -> ReflectionTestUtils.setField(player, "account", null);
            case "different-account" -> principal = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT,
                    UuidCreator.getTimeOrderedEpoch(now), family.getId(), AccountRole.ADMIN);
            case "missing-account" -> when(identities.lockCurrentAccount(actor.getId())).thenReturn(Optional.empty());
            case "locked" -> actor.changeStatus(AccountStatus.LOCKED, now);
            case "demoted" -> ReflectionTestUtils.setField(actor, "role", AccountRole.PLAYER);
            case "foreign-family" -> when(sessions.findFamilyIds(player.getId())).thenReturn(List.of());
            case "missing-family" -> when(sessions.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
            case "guest-family" -> ReflectionTestUtils.setField(family, "principalType", PrincipalType.GUEST);
            case "revoked" -> family.revoke(now);
            case "expired" -> ReflectionTestUtils.setField(family, "expiresAt", now);
            default -> throw new AssertionError(scenario);
        }
        var input = principal;
        var error = catchThrowableOfType(AppException.class, () -> service().createDraft(input, request()));
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("anonymous") ? ErrorCode.UNAUTHENTICATED : ErrorCode.FORBIDDEN);
        verifyNoInteractions(advisors, responses, versions, audits);
    }


    @Test
    void readsDetailAndAdvisorPageWithoutChangingContent() {
        var draft = draft();
        when(responses.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(advisors.findById(advisor.getId())).thenReturn(Optional.of(advisor));
        when(responses.findPage(advisor.getId(), 0, 20)).thenReturn(new PageImpl<>(List.of(draft), PageRequest.of(0, 20), 1));
        var result = service().get(principal(), draft.getId());
        assertThat(result.responseId()).isEqualTo(draft.getId());
        assertThat(result.contentText()).isEqualTo("Advice B");
        var page = service().list(principal(), advisor.getId(), 0, 20);
        assertThat(page.content()).containsExactly(result);
        assertThat(page.totalElements()).isEqualTo(1);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "10001,20", "0,0", "0,101"})
    void boundedPaginationRejectsBeforeQuery(int page, int size) {
        var error = catchThrowableOfType(AppException.class, () -> service().list(principal(), advisor.getId(), page, size));
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_FILTER);
        verifyNoInteractions(advisors, responses, audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get-null", "list-null", "review-null", "revision-null", "revision-negative"})
    void malformedReadOrReviewRejectsBeforeQuery(String scenario) {
        var error = catchThrowableOfType(AppException.class, () -> {
            switch (scenario) {
                case "get-null" -> service().get(principal(), null);
                case "list-null" -> service().list(principal(), null, 0, 20);
                case "review-null" -> service().approve(principal(), null, 0L);
                case "revision-null" -> service().disable(principal(), advisor.getId(), null);
                case "revision-negative" -> service().approve(principal(), advisor.getId(), -1L);
                default -> throw new AssertionError(scenario);
            }
        });
        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_REQUEST);
        verifyNoInteractions(advisors, responses, audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"get", "review", "list"})
    void missingReadOrReviewReturnsStableNotFound(String scenario) {
        var id = advisor.getId();
        if (scenario.equals("get")) when(responses.findById(id)).thenReturn(Optional.empty());
        else if (scenario.equals("review")) when(responses.lockCurrent(id)).thenReturn(Optional.empty());
        else when(advisors.findById(id)).thenReturn(Optional.empty());
        var error = catchThrowableOfType(AppException.class, () -> {
            switch (scenario) {
                case "get" -> service().get(principal(), id);
                case "review" -> service().disable(principal(), id, 0L);
                case "list" -> service().list(principal(), id, 0, 20);
                default -> throw new AssertionError(scenario);
            }
        });
        assertThat(error.getErrorCode()).isEqualTo(scenario.equals("list") ? ErrorCode.ADVISOR_NOT_FOUND : ErrorCode.ADVISOR_CONTENT_NOT_FOUND);
        verifyNoInteractions(audits);
    }

    @Test
    void explicitApprovalRecordsReviewerAndTimeWithoutRewritingContent() {
        var draft = draft();
        when(responses.lockCurrent(draft.getId())).thenReturn(Optional.of(draft));
        var result = service().approve(principal(), draft.getId(), 0L);
        assertThat(result.status()).isEqualTo(AdvisorResponseStatus.APPROVED);
        assertThat(result.approvedByAccountId()).isEqualTo(actor.getId());
        assertThat(result.approvedAt()).isEqualTo(now);
        assertThat(result.updatedAt()).isEqualTo(now);
        assertThat(result.contentText()).isEqualTo("Advice B");
        assertThat(result.questionVersionId()).isEqualTo(version.getId());
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(captured.capture());
        assertAudit(captured.getValue(), "ADVISOR_CONTENT_APPROVED", draft.getId(), "Approved advisor response");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void disablingDraftOrApprovedPreservesOriginalApproval(boolean approved) {
        var draft = draft();
        if (approved) draft.approve(actor, now.minusSeconds(5));
        when(responses.lockCurrent(draft.getId())).thenReturn(Optional.of(draft));
        var result = service().disable(principal(), draft.getId(), 0L);
        assertThat(result.status()).isEqualTo(AdvisorResponseStatus.DISABLED);
        assertThat(result.approvedAt()).isEqualTo(approved ? now.minusSeconds(5) : null);
        assertThat(result.approvedByAccountId()).isEqualTo(approved ? actor.getId() : null);
        assertThat(result.contentText()).isEqualTo("Advice B");
        assertThat(result.updatedAt()).isEqualTo(now);
        var captured = ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(captured.capture());
        assertAudit(captured.getValue(), "ADVISOR_CONTENT_DISABLED", draft.getId(), "Disabled advisor response");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void repeatedApprovedOrDisabledKeepsOriginalMetadataWithoutAudit(boolean approve) {
        var draft = draft();
        if (approve) draft.approve(actor, now.minusSeconds(5)); else draft.disable(now.minusSeconds(5));
        when(responses.lockCurrent(draft.getId())).thenReturn(Optional.of(draft));
        var result = approve ? service().approve(principal(), draft.getId(), 0L) : service().disable(principal(), draft.getId(), 0L);
        assertThat(result.updatedAt()).isEqualTo(now.minusSeconds(5));
        assertThat(result.approvedAt()).isEqualTo(approve ? now.minusSeconds(5) : null);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "stale-noop", "backwards-time", "family-expired-during-wait"})
    void rejectedReviewCannotChangeContentOrAudit(String scenario) {
        var draft = draft();
        if (scenario.equals("disabled")) draft.disable(now.minusSeconds(5));
        if (scenario.equals("stale-noop")) draft.approve(actor, now.minusSeconds(5));
        if (scenario.equals("backwards-time")) ReflectionTestUtils.setField(draft, "updatedAt", now.plusSeconds(1));
        when(responses.lockCurrent(draft.getId())).thenAnswer(call -> {
            if (scenario.equals("family-expired-during-wait")) ReflectionTestUtils.setField(family, "expiresAt", now);
            return Optional.of(draft);
        });
        var before = mapper.toResponse(draft);
        var error = catchThrowableOfType(AppException.class,
                () -> service().approve(principal(), draft.getId(), scenario.equals("stale-noop") ? 1L : 0L));
        assertThat(error.getErrorCode()).isEqualTo(switch (scenario) {
            case "disabled" -> ErrorCode.ADVISOR_CONTENT_STATE_CONFLICT;
            case "family-expired-during-wait" -> ErrorCode.FORBIDDEN;
            default -> ErrorCode.CONCURRENT_MODIFICATION;
        });
        assertThat(mapper.toResponse(draft)).isEqualTo(before);
        verifyNoInteractions(audits);
    }

    private void assertAudit(AdminAuditLog audit, String action, UUID target, String summary) {
        assertThat(ReflectionTestUtils.getField(audit, "actorId")).isEqualTo(player.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit, "action")).isEqualTo(action);
        assertThat(ReflectionTestUtils.getField(audit, "targetId")).isEqualTo(target.toString());
        assertThat(ReflectionTestUtils.getField(audit, "summary")).isEqualTo(summary);
        assertThat(ReflectionTestUtils.getField(audit, "createdAt")).isEqualTo(now);
    }
}
