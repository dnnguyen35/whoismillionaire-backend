package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.FiftyFiftyResponse;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.FiftyFiftyMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Owned internal commands and reload. HTTP exposure is a separate checkpoint. */
@Service
public class FiftyFiftyService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GameFiftyFiftyUseRepository uses;
    private final GameAudienceUseRepository audiences;
    private final FiftyFiftySelectionService selection;
    private final FiftyFiftyMapper mapper;
    private final GameReconciliationService reconciliation;
    private final Clock clock;

    public FiftyFiftyService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GameFiftyFiftyUseRepository uses, GameAudienceUseRepository audiences,
            FiftyFiftySelectionService selection, FiftyFiftyMapper mapper,
            GameReconciliationService reconciliation, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.uses = uses;
        this.audiences = audiences;
        this.selection = selection;
        this.mapper = mapper;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    @Transactional
    public FiftyFiftyResponse use(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number) {
        if (sessionId == null || requestId == null || number < 1 || number > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(sessionId, requestId);
        if (previous.isPresent()) {
            var receipt = previous.get();
            if (receipt.getAction() != GamePresentationAction.FIFTY_FIFTY
                    || !Integer.valueOf(number).equals(receipt.getQuestionNumber())) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            var saved = uses.findBySessionIdAndPlayerId(sessionId, principal.playerId())
                    .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
            if (!saved.getId().equals(receipt.getFiftyFiftyId()) || saved.getQuestionNumber() != number
                    || saved.isTimerEnabled() != game.isTimerEnabled()
                    || !Boolean.valueOf(saved.isTimerEnabled()).equals(receipt.getTimerEnabled())
                    || !saved.getUsedAt().equals(receipt.getRecordedAt())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            return mapper.toResponse(saved);
        }
        if (game.getActivePlayerId() == null || !Integer.valueOf(number).equals(game.getCurrentQuestionNumber())
                || (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE && game.getPhase() != GameSessionPhase.PRESENTING)) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var now = owned.now();
        reconciliation.activatePresentationIfDue(game, now);
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        if (game.isTimerEnabled() && !now.isBefore(game.getExpiresAt())) {
            // Like answer submission, rejected use commits neither timeout nor lazy activation.
            throw new AppException(ErrorCode.GAME_ANSWER_EXPIRED);
        }
        if (uses.findBySessionIdAndPlayerId(sessionId, principal.playerId()).isPresent()) {
            throw new AppException(ErrorCode.GAME_LIFELINE_ALREADY_USED);
        }
        var audience = audiences.findBySessionIdAndPlayerId(sessionId, principal.playerId());
        if (audience.isPresent() && now.isBefore(audience.get().getUsedAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (commands.findLatestRecordedAtBySessionId(sessionId).filter(time -> now.isBefore(time)).isPresent()) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var key = games.findCurrentAnswerKeyByIdAndPlayerId(sessionId, principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var eliminated = selection.selectEliminatedOptions(key.correctOption());
        var use = new GameFiftyFiftyUse(game, key.questionVersionId(), eliminated, now);
        uses.insert(use);
        games.flush();
        commands.insert(GamePresentationCommand.fiftyFifty(game, requestId, use));
        games.flush();
        return mapper.toResponse(use);
    }

    /** Successful reload reconciles lifecycle and retains the original outcome's question identity. */
    @Transactional
    public FiftyFiftyResponse current(PlayerPrincipal principal, UUID sessionId) {
        if (sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = lockOwned(principal, sessionId);
        var saved = uses.findBySessionIdAndPlayerId(sessionId, principal.playerId());
        if (saved.isPresent() && owned.now().isBefore(saved.get().getUsedAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        reconciliation.reconcileLocked(owned.game(), owned.now());
        games.flush();
        return mapper.toResponse(saved.orElse(null));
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
