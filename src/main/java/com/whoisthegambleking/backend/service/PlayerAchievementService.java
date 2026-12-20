package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.PlayerAchievementResponse;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.PlayerAchievementMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.PlayerAchievementSnapshot;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Computed personal summary; reads never reconcile games or maintain duplicate counters. */
@Service
public class PlayerAchievementService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final PlayerAchievementMapper mapper;
    private final Clock clock;

    public PlayerAchievementService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, PlayerAchievementMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.mapper = mapper;
        this.clock = clock;
    }

    // Current identity/family authorization requires write-capable refresh locks.
    @Transactional
    public List<PlayerAchievementResponse> summary(PlayerPrincipal principal) {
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
        var rows = games.findAchievementsByPlayerId(player.getId());
        var response = List.of(summarize(rows, true), summarize(rows, false));
        var after = clock.instant();
        if (!family.isActive(after)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (after.isBefore(now)) throw new AppException(ErrorCode.INTERNAL_ERROR);
        return response;
    }

    private PlayerAchievementResponse summarize(List<PlayerAchievementSnapshot> rows, boolean timerEnabled) {
        var rules = rows.stream().filter(row -> row.timerEnabled() == timerEnabled)
                .map(mapper::toRuleResponse).toList();
        long completed = rules.stream().mapToLong(rule -> rule.completedCount()).sum();
        long wins = rules.stream().mapToLong(rule -> rule.winCount()).sum();
        return mapper.toResponse(timerEnabled, completed, wins, rules);
    }
}
