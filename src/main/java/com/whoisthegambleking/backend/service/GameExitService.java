package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameExitMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Internal owned exits/results; HTTP contracts are introduced at their own checkpoint. */
@Service
public class GameExitService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GameStoppingService stopping;
    private final GameAbandonmentService abandonment;
    private final GameReconciliationService reconciliation;
    private final GameExitMapper mapper;
    private final Clock clock;

    public GameExitService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GameStoppingService stopping, GameAbandonmentService abandonment, GameReconciliationService reconciliation,
            GameExitMapper mapper, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.stopping = stopping;
        this.abandonment = abandonment;
        this.reconciliation = reconciliation;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public GameSessionResultSnapshot stop(PlayerPrincipal principal, UUID sessionId, UUID requestId) {
        return exit(principal, sessionId, requestId, GamePresentationAction.STOP);
    }

    @Transactional
    public GameSessionResultSnapshot abandon(PlayerPrincipal principal, UUID sessionId, UUID requestId) {
        return exit(principal, sessionId, requestId, GamePresentationAction.ABANDON);
    }

    @Transactional
    public GameSessionResultSnapshot result(PlayerPrincipal principal, UUID sessionId) {
        if (sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = lockOwned(principal, sessionId);
        reconciliation.reconcileLocked(owned.game(), owned.now());
        games.flush();
        return games.findResultByIdAndPlayerId(sessionId, principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT));
    }

    private GameSessionResultSnapshot exit(PlayerPrincipal principal, UUID sessionId, UUID requestId,
            GamePresentationAction action) {
        if (sessionId == null || requestId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(sessionId, requestId);
        if (previous.isPresent()) {
            var saved = previous.get();
            if (saved.getAction() != action) throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            if (!Boolean.valueOf(game.isTimerEnabled()).equals(saved.getTimerEnabled())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            return mapper.toResult(saved, game);
        }

        var now = owned.now();
        reconciliation.reconcileLocked(game, now);
        var from = game.getPhase();
        if (action == GamePresentationAction.STOP) game.finishStopped(stopping.calculate(game, now).finishedAt());
        else game.finishAbandoned(abandonment.calculate(game, now).finishedAt());
        games.flush();
        var receipt = GamePresentationCommand.exit(game, requestId, from);
        commands.insert(receipt);
        games.flush();
        return mapper.toResult(receipt, game);
    }

    private OwnedGame lockOwned(PlayerPrincipal principal, UUID sessionId) {
        var player = identities.lock(principal);
        if (player.getAccount() != null && player.getAccount().getStatus() != AccountStatus.ACTIVE) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
        families.findByIdAndPlayerId(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        var family = credentials.lockCurrentFamily(principal.authSessionId(), player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHENTICATED));
        if (family.getPrincipalType() != principal.principalType() || !family.isActive(clock.instant())) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        var game = games.lockCurrentByIdAndPlayerId(sessionId, player.getId())
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_NOT_FOUND));
        var now = clock.instant();
        if (!family.isActive(now)) throw new AppException(ErrorCode.UNAUTHENTICATED);
        return new OwnedGame(game, now.truncatedTo(ChronoUnit.MICROS));
    }

    private record OwnedGame(GameSession game, Instant now) {}
}
