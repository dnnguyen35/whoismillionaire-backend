package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.AdvisorContentRequest;
import com.whoisthegambleking.backend.dto.response.AdvisorContentResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdvisorResponseStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdvisorContentMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdvisorResponseRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class AdvisorContentService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AdvisorRepository advisors;
    private final AdvisorResponseRepository responses;
    private final QuestionVersionRepository versions;
    private final AdminAuditLogRepository audits;
    private final AdvisorContentMapper mapper;
    private final Clock clock;

    public AdvisorContentService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AdvisorRepository advisors, AdvisorResponseRepository responses, QuestionVersionRepository versions,
            AdminAuditLogRepository audits, AdvisorContentMapper mapper, Clock clock) {
        this.identities = identities;
        this.sessions = sessions;
        this.advisors = advisors;
        this.responses = responses;
        this.versions = versions;
        this.audits = audits;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorContentResponse createDraft(PlayerPrincipal principal, AdvisorContentRequest request) {
        var family = requireCurrentAdmin(principal);
        if (request == null || request.advisorId() == null || request.questionVersionId() == null || request.role() == null
                || request.suggestedOption() == null || !request.suggestedOption().matches("[ABCD]")
                || request.contentText() == null || request.contentText().strip().isEmpty()
                || request.contentText().strip().length() > 4000) {
            throw new AppException(ErrorCode.VALIDATION_ERROR);
        }
        var advisor = advisors.findById(request.advisorId()).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_NOT_FOUND));
        var version = versions.findById(request.questionVersionId())
                .orElseThrow(() -> new AppException(ErrorCode.QUESTION_VERSION_NOT_FOUND));
        var now = clock.instant();
        requireActive(family, now);
        var response = responses.saveAndFlush(new AdvisorResponse(advisor, version, request.role(),
                request.suggestedOption(), request.contentText().strip(), now));
        audit(principal, response, "ADVISOR_CONTENT_CREATED", "Created advisor response draft", now);
        responses.flush();
        return mapper.toResponse(response);
    }

    // These reads also acquire current-admin identity locks, so transactions are not read-only.
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorContentResponse get(PlayerPrincipal principal, UUID responseId) {
        requireCurrentAdmin(principal);
        if (responseId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        return mapper.toResponse(responses.findById(responseId)
                .orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND)));
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<AdvisorContentResponse> list(PlayerPrincipal principal, UUID advisorId, int page, int size) {
        requireCurrentAdmin(principal);
        if (advisorId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new AppException(ErrorCode.INVALID_FILTER);
        advisors.findById(advisorId).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_NOT_FOUND));
        return PageResponse.from(responses.findPage(advisorId, page, size).map(mapper::toResponse));
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorContentResponse approve(PlayerPrincipal principal, UUID responseId, Long expectedRevision) {
        var family = requireCurrentAdmin(principal);
        var response = lockForReview(responseId, expectedRevision);
        var now = clock.instant();
        requireReviewTime(family, response, now);
        if (response.getStatus() == AdvisorResponseStatus.DISABLED) throw new AppException(ErrorCode.ADVISOR_CONTENT_STATE_CONFLICT);
        if (response.getStatus() == AdvisorResponseStatus.DRAFT) {
            response.approve(family.getPlayer().getAccount(), now);
            audit(principal, response, "ADVISOR_CONTENT_APPROVED", "Approved advisor response", now);
            responses.flush();
        }
        return mapper.toResponse(response);
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorContentResponse disable(PlayerPrincipal principal, UUID responseId, Long expectedRevision) {
        var family = requireCurrentAdmin(principal);
        var response = lockForReview(responseId, expectedRevision);
        var now = clock.instant();
        requireReviewTime(family, response, now);
        if (response.getStatus() != AdvisorResponseStatus.DISABLED) {
            response.disable(now);
            audit(principal, response, "ADVISOR_CONTENT_DISABLED", "Disabled advisor response", now);
            responses.flush();
        }
        return mapper.toResponse(response);
    }

    private AdvisorResponse lockForReview(UUID id, Long expectedRevision) {
        if (id == null || expectedRevision == null || expectedRevision < 0) throw new AppException(ErrorCode.INVALID_REQUEST);
        var response = responses.lockCurrent(id).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_CONTENT_NOT_FOUND));
        if (response.getRevision() != expectedRevision) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        return response;
    }

    private void requireReviewTime(AuthSession family, AdvisorResponse response, Instant now) {
        requireActive(family, now);
        if (now.isBefore(response.getUpdatedAt())) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
    }

    private void audit(PlayerPrincipal actor, AdvisorResponse response, String action, String summary, Instant now) {
        audits.save(new AdminAuditLog(actor.playerId().toString(), action, response.getId().toString(), summary, now));
    }

    private void requireActive(AuthSession family, Instant now) {
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(now)) throw denied();
    }

    private AuthSession requireCurrentAdmin(PlayerPrincipal principal) {
        if (principal == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || principal.playerId() == null || principal.accountId() == null || principal.authSessionId() == null) throw denied();
        var player = identities.lockCurrentPlayer(principal.playerId()).orElseThrow(this::denied);
        if (player.getAccount() == null || !player.getAccount().getId().equals(principal.accountId())) throw denied();
        var account = identities.lockCurrentAccount(principal.accountId()).orElseThrow(this::denied);
        if (account.getRole() != AccountRole.ADMIN || account.getStatus() != AccountStatus.ACTIVE) throw denied();
        if (!sessions.findFamilyIds(player.getId()).contains(principal.authSessionId())) throw denied();
        var family = sessions.lockCurrentFamily(principal.authSessionId(), player.getId()).orElseThrow(this::denied);
        requireActive(family, clock.instant());
        return family;
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
}
