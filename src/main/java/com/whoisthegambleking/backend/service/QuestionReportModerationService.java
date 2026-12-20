package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AdminQuestionReportDetailResponse;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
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

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class QuestionReportModerationService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final QuestionReportRepository reports;
    private final QuestionVersionRepository versions;
    private final QuestionReportMapper mapper;
    private final Clock clock;
    private final AdminAuditLogRepository audits;

    public QuestionReportModerationService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, QuestionReportRepository reports, QuestionVersionRepository versions,
            QuestionReportMapper mapper, Clock clock, AdminAuditLogRepository audits) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.reports = reports;
        this.versions = versions;
        this.mapper = mapper;
        this.clock = clock;
        this.audits = audits;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdminQuestionReportDetailResponse review(PlayerPrincipal principal, UUID id, QuestionReportStatus target,
            Long expectedRevision, String note) {
        var access = authorize(principal);
        if (id == null || target == null || expectedRevision == null || expectedRevision < 0
                || note == null || note.isBlank() || note.length() > 1000) {
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }
        var report = reports.lockCurrent(id).orElseThrow(() -> new AppException(ErrorCode.QUESTION_REPORT_NOT_FOUND));
        var now = clock.instant();
        active(access.family(), principal, now);
        if (now.isBefore(access.now()) || now.isBefore(report.getCreatedAt())) throw new AppException(ErrorCode.INTERNAL_ERROR);
        if (report.getRevision() != expectedRevision) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        if (report.getStatus() != QuestionReportStatus.OPEN || target == QuestionReportStatus.OPEN) {
            throw new AppException(ErrorCode.QUESTION_REPORT_STATE_CONFLICT);
        }
        var at = now.truncatedTo(ChronoUnit.MICROS);
        report.review(target, principal.playerId(), note.strip(), at);
        audits.save(new AdminAuditLog(principal.playerId().toString(), "QUESTION_REPORT_REVIEWED", id.toString(),
                "OPEN -> " + target.name(), at));
        reports.flush();
        var version = versions.findById(report.getQuestionVersionId()).orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var response = mapper.toDetail(report, version);
        finish(new Access(access.family(), now), principal);
        return response;
    }

    private Access authorize(PlayerPrincipal principal) {
        var player = identities.lock(principal);
        var account = player.getAccount();
        if (account != null && account.getStatus() != AccountStatus.ACTIVE) throw new AppException(ErrorCode.FORBIDDEN);
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || account == null || account.getRole() != AccountRole.ADMIN) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var now = clock.instant();
        active(family, principal, now);
        return new Access(family, now);
    }

    private void active(AuthSession family, PlayerPrincipal principal, Instant now) {
        if (family.getPrincipalType() != principal.principalType() || !family.isActive(now)) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
    }

    private void finish(Access access, PlayerPrincipal principal) {
        var after = clock.instant();
        active(access.family(), principal, after);
        if (after.isBefore(access.now())) throw new AppException(ErrorCode.INTERNAL_ERROR);
    }

    private record Access(AuthSession family, Instant now) {}
}
