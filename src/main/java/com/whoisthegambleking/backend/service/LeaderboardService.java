package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.LeaderboardResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameMode;
import com.whoisthegambleking.backend.enums.LeaderboardPeriod;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.LeaderboardMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameRuleActivationRepository;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.LeaderboardRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Current viewers read one resolved CHALLENGE board; no game or ranking state is changed. */
@Service
public class LeaderboardService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final LeaderboardCriteriaService criteria;
    private final GameRuleActivationRepository activations;
    private final GameRuleRepository rules;
    private final LeaderboardRepository boards;
    private final LeaderboardMapper mapper;
    private final Clock clock;

    public LeaderboardService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, LeaderboardCriteriaService criteria,
            GameRuleActivationRepository activations, GameRuleRepository rules, LeaderboardRepository boards,
            LeaderboardMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.criteria = criteria;
        this.activations = activations;
        this.rules = rules;
        this.boards = boards;
        this.mapper = mapper;
        this.clock = clock;
    }

    // Current identity/family refresh locks need a write-capable transaction, not readOnly.
    @Transactional
    public LeaderboardResponse list(PlayerPrincipal principal, UUID ruleSetId, Boolean timerEnabled,
            LeaderboardPeriod period, Integer page, Integer size) {
        var player = identities.lock(principal);
        if (player.getAccount() != null && player.getAccount().getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var now = clock.instant();
        if (family.getPrincipalType() != principal.principalType() || !family.isActive(now)) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        var resolved = criteria.resolve(period, timerEnabled, page, size);
        var resolvedRuleId = ruleSetId == null
                ? activations.findCurrentRuleSetId(GameMode.CHALLENGE)
                        .orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_UNAVAILABLE))
                : ruleSetId;
        var rule = rules.findById(resolvedRuleId)
                .orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_NOT_FOUND));
        if (resolved.timerEnabled() ? !rule.isTimedAllowed() : !rule.isUntimedAllowed()) {
            throw new AppException(ErrorCode.GAME_TIMER_NOT_SUPPORTED);
        }
        var ranking = boards.findPage(resolvedRuleId, resolved.timerEnabled(), resolved.periodStart(),
                resolved.periodEnd(), resolved.page(), resolved.size());
        var response = mapper.toResponse(rule, resolved, PageResponse.from(ranking.map(mapper::toEntry)));
        var after = clock.instant();
        if (!family.isActive(after)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (after.isBefore(now)) throw new AppException(ErrorCode.INTERNAL_ERROR);
        return response;
    }
}
