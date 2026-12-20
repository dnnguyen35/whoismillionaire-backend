package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.GameSessionResultResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameExitMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owned finalized CHALLENGE metadata. Reading history never reconciles or changes a game. */
@Service
public class GameHistoryService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GameExitMapper mapper;
    private final Clock clock;

    public GameHistoryService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GameExitMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.mapper = mapper;
        this.clock = clock;
    }

    // Identity/family refresh uses pessimistic locks; do not mark this transaction readOnly.
    @Transactional
    public PageResponse<GameSessionResultResponse> list(PlayerPrincipal principal, Boolean timerEnabled,
            GameSessionResult result, int page, int size) {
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
        if (page < 0 || page > 10000 || size < 1 || size > 100) {
            throw new AppException(ErrorCode.INVALID_FILTER, "Page must be 0 to 10000 and size 1 to 100");
        }
        var history = games.findHistoryByPlayerId(player.getId(), timerEnabled, result, page, size);
        var response = PageResponse.from(history.map(mapper::toResponse));
        var after = clock.instant();
        if (!family.isActive(after)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        if (after.isBefore(now)) throw new AppException(ErrorCode.INTERNAL_ERROR);
        return response;
    }
}
