package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AdvisorResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.entity.Advisor;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.entity.AuthSession;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdvisorMapper;
import com.whoisthegambleking.backend.repository.AdvisorRepository;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class AdvisorAdministrationService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final AdvisorRepository advisors;
    private final AdminAuditLogRepository audits;
    private final AdvisorMapper mapper;
    private final Clock clock;

    public AdvisorAdministrationService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            AdvisorRepository advisors, AdminAuditLogRepository audits, AdvisorMapper mapper, Clock clock) {
        this.identities = identities;
        this.sessions = sessions;
        this.advisors = advisors;
        this.audits = audits;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorResponse create(PlayerPrincipal principal, String displayName) {
        var family = requireCurrentAdmin(principal);
        if (displayName == null || displayName.strip().isEmpty() || displayName.strip().length() > 100) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Display name must contain 1 to 100 characters");
        }
        var now = clock.instant();
        requireActive(family, now);
        var advisor = advisors.saveAndFlush(new Advisor(displayName.strip(), now));
        audits.save(new AdminAuditLog(principal.playerId().toString(), "ADVISOR_CREATED", advisor.getId().toString(),
                "Created advisor", now));
        advisors.flush();
        return mapper.toResponse(advisor);
    }

    // Fresh identity locks are required for reads too, so these are not read-only transactions.
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorResponse get(PlayerPrincipal principal, UUID advisorId) {
        requireCurrentAdmin(principal);
        if (advisorId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        return mapper.toResponse(advisors.findById(advisorId)
                .orElseThrow(() -> new AppException(ErrorCode.ADVISOR_NOT_FOUND)));
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<AdvisorResponse> list(PlayerPrincipal principal, int page, int size) {
        requireCurrentAdmin(principal);
        if (page < 0 || page > 10000 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.INVALID_FILTER, "Page must be 0 to 10000 and size 1 to 100");
        }
        return PageResponse.from(advisors.findPage(page, size).map(mapper::toResponse));
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdvisorResponse changeEnabled(PlayerPrincipal principal, UUID advisorId, Boolean enabled, Long expectedRevision) {
        var family = requireCurrentAdmin(principal);
        if (advisorId == null || enabled == null || expectedRevision == null || expectedRevision < 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var advisor = advisors.lockCurrent(advisorId).orElseThrow(() -> new AppException(ErrorCode.ADVISOR_NOT_FOUND));
        var now = clock.instant(); // Read time again after waiting for the advisor lock.
        requireActive(family, now);
        if (advisor.getRevision() != expectedRevision || now.isBefore(advisor.getUpdatedAt())) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
        if (advisor.isEnabled() != enabled) {
            advisor.changeEnabled(enabled, now);
            audits.save(new AdminAuditLog(principal.playerId().toString(), "ADVISOR_ENABLED_CHANGED", advisorId.toString(),
                    "Advisor enabled=" + enabled, now));
            advisors.flush();
        }
        return mapper.toResponse(advisor);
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
