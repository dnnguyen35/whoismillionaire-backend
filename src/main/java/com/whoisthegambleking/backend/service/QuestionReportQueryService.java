package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AdminQuestionReportDetailResponse;
import com.whoisthegambleking.backend.dto.response.AdminQuestionReportResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.dto.response.QuestionReportResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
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

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class QuestionReportQueryService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final QuestionReportRepository reports;
    private final QuestionVersionRepository versions;
    private final QuestionReportMapper mapper;
    private final Clock clock;
    private final QuestionReportQueryRepository queries;

    public QuestionReportQueryService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, QuestionReportRepository reports, QuestionVersionRepository versions,
            QuestionReportMapper mapper, Clock clock, QuestionReportQueryRepository queries) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.reports = reports;
        this.versions = versions;
        this.mapper = mapper;
        this.clock = clock;
        this.queries = queries;
    }

    // Authorization refreshes identity/family under pessimistic locks, so these are normal transactions.
    @Transactional
    public QuestionReportResponse getOwned(PlayerPrincipal principal, UUID id) {
        var access = authorize(principal, false);
        if (id == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var report = reports.findCurrentByIdAndPlayerId(id, principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.QUESTION_REPORT_NOT_FOUND));
        var response = mapper.toOwner(report);
        finish(access, principal);
        return response;
    }

    @Transactional
    public PageResponse<QuestionReportResponse> listOwned(PlayerPrincipal principal, QuestionReportStatus status, Integer page, Integer size) {
        var access = authorize(principal, false);
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? 20 : size;
        bounds(resolvedPage, resolvedSize);
        var response = PageResponse.from(queries.findPage(principal.playerId(), status, null, resolvedPage, resolvedSize).map(mapper::toOwner));
        finish(access, principal);
        return response;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdminQuestionReportDetailResponse getAdmin(PlayerPrincipal principal, UUID id) {
        var access = authorize(principal, true);
        if (id == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var report = reports.findCurrentById(id).orElseThrow(() -> new AppException(ErrorCode.QUESTION_REPORT_NOT_FOUND));
        var version = versions.findById(report.getQuestionVersionId()).orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var response = mapper.toDetail(report, version);
        finish(access, principal);
        return response;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<AdminQuestionReportResponse> listAdmin(PlayerPrincipal principal, QuestionReportStatus status,
            UUID playerId, UUID versionId, Integer page, Integer size) {
        var access = authorize(principal, true);
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? 20 : size;
        bounds(resolvedPage, resolvedSize);
        var response = PageResponse.from(queries.findPage(playerId, status, versionId, resolvedPage, resolvedSize).map(mapper::toAdmin));
        finish(access, principal);
        return response;
    }

    private void bounds(int page, int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new AppException(ErrorCode.INVALID_FILTER);
    }

    private Access authorize(PlayerPrincipal principal, boolean admin) {
        var player = identities.lock(principal);
        var account = player.getAccount();
        if (account != null && account.getStatus() != AccountStatus.ACTIVE) throw new AppException(ErrorCode.FORBIDDEN);
        if (admin && (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || account == null || account.getRole() != AccountRole.ADMIN)) {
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
