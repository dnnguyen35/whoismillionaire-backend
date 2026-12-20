package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.GameRuleActivationResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleSummaryResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.entity.AdminAuditLog;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameRuleActivationMapper;
import com.whoisthegambleking.backend.mapper.GameRuleMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.UUID;

@Service
public class GameRuleAdministrationService {
    private final LoginIdentityRepository identities;
    private final RefreshTokenRepository sessions;
    private final GameRuleVersionService versions;
    private final AdminAuditLogRepository audits;
    private final Clock clock;
    private final GameRuleActivationRepository activations;
    private final GameRuleRepository rules;
    private final GameRuleActivationMapper mapper;
    private final GameRuleMapper ruleMapper;

    public GameRuleAdministrationService(LoginIdentityRepository identities, RefreshTokenRepository sessions,
            GameRuleVersionService versions, AdminAuditLogRepository audits, Clock clock,
            GameRuleActivationRepository activations, GameRuleRepository rules, GameRuleActivationMapper mapper,
            GameRuleMapper ruleMapper) {
        this.identities = identities;
        this.sessions = sessions;
        this.versions = versions;
        this.audits = audits;
        this.clock = clock;
        this.activations = activations;
        this.rules = rules;
        this.mapper = mapper;
        this.ruleMapper = ruleMapper;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public UUID create(PlayerPrincipal principal, GameRuleRequest request) {
        requireCurrentAdmin(principal);
        UUID id = versions.create(request);
        audits.save(new AdminAuditLog(principal.playerId().toString(), "GAME_RULE_CREATED", id.toString(),
                "Created game rule version", clock.instant()));
        return id;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public GameRuleActivationResponse activate(PlayerPrincipal principal, GameMode mode, UUID ruleSetId, Long expectedRevision) {
        requireCurrentAdmin(principal);
        if (mode == null || ruleSetId == null || expectedRevision == null || expectedRevision < 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var activation = activations.lockCurrent(mode).orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        if (activation.getRevision() != expectedRevision) throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        var target = rules.findById(ruleSetId).orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_NOT_FOUND));
        var previous = activation.getRuleSet();
        if (previous == null || !previous.getId().equals(ruleSetId)) {
            var now = clock.instant();
            activation.activate(target, now);
            audits.save(new AdminAuditLog(principal.playerId().toString(), "GAME_RULE_ACTIVATED", ruleSetId.toString(),
                    "Activated game rule version; previous=" + (previous == null ? "none" : previous.getId()), now));
            activations.flush();
        }
        return mapper.toResponse(activation);
    }

    // These transactions also take fresh admin identity locks; they are not read-only.
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public GameRuleResponse get(PlayerPrincipal principal, UUID ruleSetId) {
        requireCurrentAdmin(principal);
        if (ruleSetId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        return ruleMapper.toResponse(rules.findById(ruleSetId).orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_NOT_FOUND)));
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<GameRuleSummaryResponse> list(PlayerPrincipal principal, int page, int size) {
        requireCurrentAdmin(principal);
        if (page < 0 || page > 10000 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.INVALID_FILTER, "Page must be 0 to 10000 and size 1 to 100");
        }
        return PageResponse.from(rules.findPage(page, size).map(ruleMapper::toSummary));
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public GameRuleActivationResponse getActivation(PlayerPrincipal principal, GameMode mode) {
        requireCurrentAdmin(principal);
        if (mode == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        return mapper.toResponse(activations.findByMode(mode).orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR)));
    }

    private void requireCurrentAdmin(PlayerPrincipal principal) {
        if (principal == null) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || principal.playerId() == null || principal.accountId() == null || principal.authSessionId() == null) throw denied();
        var player = identities.lockCurrentPlayer(principal.playerId()).orElseThrow(this::denied);
        if (player.getAccount() == null || !player.getAccount().getId().equals(principal.accountId())) throw denied();
        var account = identities.lockCurrentAccount(principal.accountId()).orElseThrow(this::denied);
        if (account.getRole() != AccountRole.ADMIN || account.getStatus() != AccountStatus.ACTIVE) throw denied();
        if (!sessions.findFamilyIds(player.getId()).contains(principal.authSessionId())) throw denied();
        var family = sessions.lockCurrentFamily(principal.authSessionId(), player.getId()).orElseThrow(this::denied);
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(clock.instant())) throw denied();
    }

    private AppException denied() { return new AppException(ErrorCode.FORBIDDEN); }
}
