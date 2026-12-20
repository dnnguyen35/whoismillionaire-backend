package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.entity.Player;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AvatarCode;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.enums.QuestionReportStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.QuestionReportMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.QuestionReportQueryRepository;
import com.whoisthegambleking.backend.repository.QuestionReportRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionReportSnapshot;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QuestionReportQueryServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-12T04:00:00Z");
    private final CurrentIdentityService identities = mock(CurrentIdentityService.class);
    private final AuthSessionRepository families = mock(AuthSessionRepository.class);
    private final RefreshTokenRepository credentials = mock(RefreshTokenRepository.class);
    private final QuestionReportRepository reports = mock(QuestionReportRepository.class);
    private final QuestionVersionRepository versions = mock(QuestionVersionRepository.class);
    private final QuestionReportMapper mapper = Mappers.getMapper(QuestionReportMapper.class);
    private final Player player = new Player("Administrator", AvatarCode.AVATAR_01, NOW.minusSeconds(60));
    private final Account account = new Account("admin@test.invalid", "hash", AccountRole.ADMIN, NOW.minusSeconds(60));
    private final AuthSession family = new AuthSession(player, PrincipalType.ACCOUNT, NOW.minusSeconds(30), NOW.plusSeconds(60));
    private final PlayerPrincipal principal = new PlayerPrincipal(player.getId(), PrincipalType.ACCOUNT, account.getId(), family.getId(), AccountRole.ADMIN);
    private final UUID versionId = new UUID(0, 3);
    private final QuestionReport report = new QuestionReport(player.getId(), new UUID(0, 1), 1, versionId,
            new UUID(0, 4), new UUID(0, 2), "Report wording", NOW.minusSeconds(1));
    private final QuestionVersion version = mock(QuestionVersion.class);

    @BeforeEach void eligible() {
        player.linkAccount(account, NOW.minusSeconds(60));
        when(identities.lock(principal)).thenReturn(player);
        when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.of(family));
        when(versions.findById(versionId)).thenReturn(Optional.of(version));
        var question = mock(Question.class); when(question.getSourceId()).thenReturn("Q_FROZEN");
        when(version.getQuestion()).thenReturn(question); when(version.getVersion()).thenReturn(1);
        when(version.getQuestionText()).thenReturn("Historical private question");
        when(version.getOptionA()).thenReturn("A"); when(version.getOptionB()).thenReturn("B");
        when(version.getOptionC()).thenReturn("C"); when(version.getOptionD()).thenReturn("D");
        when(version.getCorrectAnswer()).thenReturn("B"); when(version.getExplanation()).thenReturn("Private explanation");
    }
    private void error(Runnable action, ErrorCode code) {
        var failure = catchThrowableOfType(AppException.class, action::run);
        assertThat(failure).isNotNull(); assertThat(failure.getErrorCode()).isEqualTo(code);
    }
    private final QuestionReportQueryRepository queries = mock(QuestionReportQueryRepository.class);
    private QuestionReportQueryService service(Clock clock) {
        return new QuestionReportQueryService(identities, families, credentials, reports, versions, mapper, clock, queries);
    }
    private QuestionReportQueryService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private QuestionReportSnapshot row() {
        return new QuestionReportSnapshot(report.getId(), player.getId(), report.getSessionId(), 1, versionId,
                report.getDescription(), report.getStatus(), report.getCreatedAt(), null, 0);
    }

    @Test void ownerDetailContainsExactlySafeFieldsAndNeverLoadsAnswerVersion() {
        when(reports.findCurrentByIdAndPlayerId(report.getId(), player.getId())).thenReturn(Optional.of(report));
        ReflectionTestUtils.setField(report, "reviewNote", "Private answer");
        var response = service().getOwned(principal, report.getId());
        assertThat(response.id()).isEqualTo(report.getId()); assertThat(response.description()).isEqualTo("Report wording");
        var json = JsonMapper.builder().build(); var data = json.readTree(json.writeValueAsString(response));
        assertThat(data.propertyNames()).containsExactlyInAnyOrder("id", "sessionId", "questionNumber", "description", "status", "createdAt", "reviewedAt");
        assertThat(data.toString()).doesNotContain("Private answer", "correctAnswer", "questionVersionId", "reviewerPlayerId");
        verifyNoInteractions(versions, queries);
    }

    @Test void ownerListDefaultsAndFilterUseOnlyAuthenticatedPlayerAndPreservePage() {
        when(queries.findPage(player.getId(), QuestionReportStatus.OPEN, null, 0, 20))
                .thenReturn(new PageImpl<>(List.of(row()), PageRequest.of(0, 20), 1));
        var response = service().listOwned(principal, QuestionReportStatus.OPEN, null, null);
        assertThat(response.page()).isZero(); assertThat(response.size()).isEqualTo(20);
        assertThat(response.totalElements()).isEqualTo(1); assertThat(response.content().getFirst().id()).isEqualTo(report.getId());
        verifyNoInteractions(versions);
    }

    @Test void adminDetailMapsOnlyBoundHistoricalVersionAndExplicitAdminFields() {
        when(reports.findCurrentById(report.getId())).thenReturn(Optional.of(report));
        var response = service().getAdmin(principal, report.getId());
        assertThat(response.questionVersionId()).isEqualTo(versionId);
        assertThat(response.question().sourceId()).isEqualTo("Q_FROZEN");
        assertThat(response.question().version()).isEqualTo(1); assertThat(response.question().correctAnswer()).isEqualTo("B");
        assertThat(response.question().options()).hasSize(4); assertThat(response.question().explanation()).isEqualTo("Private explanation");
    }

    @Test void adminListForwardsAllFiltersAndMaximumBoundsWithEmptyTotal() {
        when(queries.findPage(player.getId(), QuestionReportStatus.RESOLVED, versionId, 10000, 100))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(10000, 100), 3));
        var result = service().listAdmin(principal, QuestionReportStatus.RESOLVED, player.getId(), versionId, 10000, 100);
        assertThat(result.content()).isEmpty(); assertThat(result.totalElements()).isEqualTo(3);
        assertThat(result.page()).isEqualTo(10000); assertThat(result.size()).isEqualTo(100);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void missingOrForeignDetailUsesSameNotFound(boolean admin) {
        error(() -> { if (admin) service().getAdmin(principal, report.getId()); else service().getOwned(principal, report.getId()); }, ErrorCode.QUESTION_REPORT_NOT_FOUND);
    }

    @ParameterizedTest @ValueSource(strings = {"page-low", "page-high", "size-low", "size-high"})
    void rejectsOutOfRangePageBeforeRepository(String value) {
        int page = value.equals("page-low") ? -1 : value.equals("page-high") ? 10001 : 0;
        int size = value.equals("size-low") ? 0 : value.equals("size-high") ? 101 : 20;
        error(() -> service().listOwned(principal, null, page, size), ErrorCode.INVALID_FILTER);
        verifyNoInteractions(queries);
    }

    @Test void currentPlayerRoleCannotUseStaleAdminClaim() {
        ReflectionTestUtils.setField(account, "role", AccountRole.PLAYER);
        error(() -> service().listAdmin(principal, null, null, null, null, null), ErrorCode.FORBIDDEN);
        verifyNoInteractions(queries, reports);
    }

    @Test void guestCanReadOwnReportButCannotReadAdminContent() {
        ReflectionTestUtils.setField(player, "account", null);
        ReflectionTestUtils.setField(family, "principalType", PrincipalType.GUEST);
        var guest = new PlayerPrincipal(player.getId(), PrincipalType.GUEST, null, family.getId(), null);
        when(identities.lock(guest)).thenReturn(player);
        when(reports.findCurrentByIdAndPlayerId(report.getId(), player.getId())).thenReturn(Optional.of(report));
        assertThat(service().getOwned(guest, report.getId()).id()).isEqualTo(report.getId());
        error(() -> service().getAdmin(guest, report.getId()), ErrorCode.FORBIDDEN);
    }

    @ParameterizedTest @ValueSource(strings = {"locked", "discovery", "family", "kind", "revoked", "expiry"})
    void currentAuthorizationDeniesBeforeReportRead(String reason) {
        if (reason.equals("locked")) account.changeStatus(AccountStatus.LOCKED, NOW);
        if (reason.equals("discovery")) when(families.findByIdAndPlayerId(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (reason.equals("family")) when(credentials.lockCurrentFamily(family.getId(), player.getId())).thenReturn(Optional.empty());
        if (reason.equals("kind")) ReflectionTestUtils.setField(family, "principalType", PrincipalType.GUEST);
        if (reason.equals("revoked")) family.revoke(NOW);
        var clock = Clock.fixed(reason.equals("expiry") ? family.getExpiresAt() : NOW, ZoneOffset.UTC);
        error(() -> service(clock).getOwned(principal, report.getId()), reason.equals("locked") ? ErrorCode.FORBIDDEN : ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(reports, queries);
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "backward"})
    void readRechecksFinalClockBeforeReturning(String reason) {
        when(reports.findCurrentByIdAndPlayerId(report.getId(), player.getId())).thenReturn(Optional.of(report));
        var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, reason.equals("expiry") ? family.getExpiresAt() : NOW.minusNanos(1));
        error(() -> service(clock).getOwned(principal, report.getId()), reason.equals("expiry") ? ErrorCode.UNAUTHENTICATED : ErrorCode.INTERNAL_ERROR);
    }
}
