package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AdminStatisticsResponse;
import com.whoisthegambleking.backend.enums.AccountRole;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.AdminStatisticsPeriod;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.PrincipalType;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AdminStatisticsMapper;
import com.whoisthegambleking.backend.repository.AdminStatisticsRepository;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminStatisticsService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final AdminStatisticsCriteriaService criteria;
    private final GameRuleRepository rules;
    private final AdminStatisticsRepository statistics;
    private final AdminStatisticsMapper mapper;
    private final Clock clock;

    public AdminStatisticsService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, AdminStatisticsCriteriaService criteria, GameRuleRepository rules,
            AdminStatisticsRepository statistics, AdminStatisticsMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.criteria = criteria;
        this.rules = rules;
        this.statistics = statistics;
        this.mapper = mapper;
        this.clock = clock;
    }

    // Refresh locks require a normal transaction, even though statistics never change persisted state.
    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public AdminStatisticsResponse get(PlayerPrincipal principal, UUID ruleSetId, AdminStatisticsPeriod period) {
        var player = identities.lock(principal);
        var account = player.getAccount();
        if (principal.principalType() != PrincipalType.ACCOUNT || principal.role() != AccountRole.ADMIN
                || account == null || account.getRole() != AccountRole.ADMIN || account.getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var resolved = criteria.resolve(period, ruleSetId);
        if (family.getPrincipalType() != PrincipalType.ACCOUNT || !family.isActive(resolved.generatedAt())) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        if (ruleSetId != null && rules.findById(ruleSetId).isEmpty()) {
            throw new AppException(ErrorCode.GAME_RULE_NOT_FOUND);
        }
        var counts = statistics.aggregate(resolved.ruleSetId(), resolved.periodStart(), resolved.periodEnd());
        var response = mapper.toResponse(resolved, mapper.toTimings(counts));
        var after = clock.instant();
        if (after.isBefore(resolved.generatedAt())) throw new AppException(ErrorCode.INTERNAL_ERROR);
        if (!family.isActive(after)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        return response;
    }
}
