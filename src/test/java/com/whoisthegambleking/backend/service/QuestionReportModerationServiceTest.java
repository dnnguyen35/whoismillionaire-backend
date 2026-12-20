package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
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
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.QuestionReportRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QuestionReportModerationServiceTest {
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
    private final AdminAuditLogRepository audits = mock(AdminAuditLogRepository.class);
    private QuestionReportModerationService service(Clock clock) {
        return new QuestionReportModerationService(identities, families, credentials, reports, versions, mapper, clock, audits);
    }
    private QuestionReportModerationService service() { return service(Clock.fixed(NOW, ZoneOffset.UTC)); }
    private void available() { when(reports.lockCurrent(report.getId())).thenReturn(Optional.of(report)); }

    @ParameterizedTest @ValueSource(strings = {"RESOLVED", "DISMISSED"})
    void reviewsOnceAtClockTimeWithNormalizedPrivateNoteAndSafeAudit(String target) {
        available(); doAnswer(call -> { ReflectionTestUtils.setField(report, "revision", 1L); return null; }).when(reports).flush();
        String note = target.equals("RESOLVED") ? "x".repeat(1000) : "\u2003Private\nnote\u2003";
        var result = service().review(principal, report.getId(), QuestionReportStatus.valueOf(target), 0L, note);
        assertThat(result.status()).isEqualTo(QuestionReportStatus.valueOf(target));
        assertThat(result.revision()).isEqualTo(1); assertThat(result.reviewedAt()).isEqualTo(NOW);
        assertThat(result.reviewNote()).isEqualTo(note.strip()); assertThat(result.reviewerPlayerId()).isEqualTo(player.getId());
        assertThat(report.getDescription()).isEqualTo("Report wording"); assertThat(result.questionVersionId()).isEqualTo(versionId);
        var capture = ArgumentCaptor.forClass(AdminAuditLog.class); verify(audits).save(capture.capture());
        var audit = capture.getValue();
        assertThat(ReflectionTestUtils.getField(audit, "summary")).isEqualTo("OPEN -> " + target);
        assertThat(ReflectionTestUtils.getField(audit, "targetId")).isEqualTo(report.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit, "actorId")).isEqualTo(player.getId().toString());
        assertThat(ReflectionTestUtils.getField(audit, "createdAt")).isEqualTo(NOW);
        assertThat(((UUID) ReflectionTestUtils.getField(audit, "id")).version()).isEqualTo(7);
    }

    @ParameterizedTest @ValueSource(strings = {"id", "target", "revision", "negative", "note", "blank", "long"})
    void rejectsInvalidReviewInputWithoutReportOrAuditAccess(String field) {
        String note = switch (field) { case "note" -> null; case "blank" -> "\u2003\t"; case "long" -> "😀".repeat(501); default -> "Checked"; };
        error(() -> service().review(principal, field.equals("id") ? null : report.getId(),
                field.equals("target") ? null : QuestionReportStatus.RESOLVED, field.equals("revision") ? null : field.equals("negative") ? -1L : 0L, note), ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(reports, audits);
    }

    @Test void missingReportUsesNotFound() {
        error(() -> service().review(principal, report.getId(), QuestionReportStatus.RESOLVED, 0L, "Checked"), ErrorCode.QUESTION_REPORT_NOT_FOUND);
        verifyNoInteractions(audits);
    }

    @Test void revisionConflictPrecedesTerminalStateAndDoesNotMutateAnything() {
        available(); ReflectionTestUtils.setField(report, "status", QuestionReportStatus.RESOLVED);
        ReflectionTestUtils.setField(report, "revision", 1L);
        error(() -> service().review(principal, report.getId(), QuestionReportStatus.DISMISSED, 0L, "Checked"), ErrorCode.CONCURRENT_MODIFICATION);
        assertThat(report.getStatus()).isEqualTo(QuestionReportStatus.RESOLVED); assertThat(report.getRevision()).isEqualTo(1);
        verifyNoInteractions(audits);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void cannotReopenOrReviewTerminalReportWithMatchingRevision(boolean terminal) {
        available(); if (terminal) ReflectionTestUtils.setField(report, "status", QuestionReportStatus.DISMISSED);
        error(() -> service().review(principal, report.getId(), terminal ? QuestionReportStatus.RESOLVED : QuestionReportStatus.OPEN, 0L, "Checked"), ErrorCode.QUESTION_REPORT_STATE_CONFLICT);
        verifyNoInteractions(audits);
    }

    @Test void staleAdminClaimCannotMutateReport() {
        ReflectionTestUtils.setField(account, "role", AccountRole.PLAYER);
        error(() -> service().review(principal, report.getId(), QuestionReportStatus.RESOLVED, 0L, "Checked"), ErrorCode.FORBIDDEN);
        verifyNoInteractions(reports, audits);
    }

    @Test void revokedFamilyCannotMutateReport() {
        family.revoke(NOW);
        error(() -> service().review(principal, report.getId(), QuestionReportStatus.RESOLVED, 0L, "Checked"), ErrorCode.UNAUTHENTICATED);
        verifyNoInteractions(reports, audits);
    }

    @Test void backwardClockBeforeCreationRejectsReview() {
        available(); ReflectionTestUtils.setField(report, "createdAt", NOW.plusSeconds(1));
        error(() -> service().review(principal, report.getId(), QuestionReportStatus.RESOLVED, 0L, "Checked"), ErrorCode.INTERNAL_ERROR);
        assertThat(report.getStatus()).isEqualTo(QuestionReportStatus.OPEN); verifyNoInteractions(audits);
    }

    @Test void expiryAfterReportLockRejectsMutation() {
        available(); var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, family.getExpiresAt());
        error(() -> service(clock).review(principal, report.getId(), QuestionReportStatus.RESOLVED, 0L, "Checked"), ErrorCode.UNAUTHENTICATED);
        assertThat(report.getStatus()).isEqualTo(QuestionReportStatus.OPEN); verifyNoInteractions(audits);
    }

    @ParameterizedTest @ValueSource(strings = {"expiry", "backward"})
    void finalClockIsCheckedAfterMutationAndAuditFlush(String reason) {
        available(); var clock = mock(Clock.class); when(clock.instant()).thenReturn(NOW, NOW, reason.equals("expiry") ? family.getExpiresAt() : NOW.minusNanos(1));
        error(() -> service(clock).review(principal, report.getId(), QuestionReportStatus.RESOLVED, 0L, "Checked"), reason.equals("expiry") ? ErrorCode.UNAUTHENTICATED : ErrorCode.INTERNAL_ERROR);
        assertThat(report.getStatus()).isEqualTo(QuestionReportStatus.RESOLVED);
        // Integration checks establish that the real transaction rolls this mutation and its audit back.
    }
}
