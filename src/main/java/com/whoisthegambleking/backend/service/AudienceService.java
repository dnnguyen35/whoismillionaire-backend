package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.AudienceMapper;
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
import java.util.List;

/** Owned internal commands and reload. HTTP exposure is a separate checkpoint. */
@Service
public class AudienceService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GameAudienceUseRepository uses;
    private final GameFiftyFiftyUseRepository fifties;
    private final AudienceDistributionService distribution;
    private final AudienceProjectionService projection;
    private final AudienceMapper mapper;
    private final GameReconciliationService reconciliation;
    private final Clock clock;

    public AudienceService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GameAudienceUseRepository uses, GameFiftyFiftyUseRepository fifties,
            AudienceDistributionService distribution, AudienceProjectionService projection, AudienceMapper mapper,
            GameReconciliationService reconciliation, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.uses = uses;
        this.fifties = fifties;
        this.distribution = distribution;
        this.projection = projection;
        this.mapper = mapper;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    @Transactional
    public AudienceResponse use(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number) {
        if (sessionId == null || requestId == null || number < 1 || number > 100) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(sessionId, requestId);
        if (previous.isPresent()) {
            var receipt = previous.get();
            if (receipt.getAction() != GamePresentationAction.ASK_AUDIENCE
                    || !Integer.valueOf(number).equals(receipt.getQuestionNumber())) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            var saved = uses.findBySessionIdAndPlayerId(sessionId, principal.playerId())
                    .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
            if (!saved.getId().equals(receipt.getAudienceId()) || saved.getQuestionNumber() != number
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
        if (commands.findLatestRecordedAtBySessionId(sessionId).filter(time -> now.isBefore(time)).isPresent()) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var key = games.findCurrentAnswerKeyByIdAndPlayerId(sessionId, principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var fifty = matchingFifty(game, number, key.questionVersionId(), now);
        var eliminated = eliminatedOptions(fifty);
        var poll = distribution.generate(key.correctOption(), eliminated);
        var use = new GameAudienceUse(game, key.questionVersionId(), key.correctOption(), poll, fifty, now);
        uses.insert(use);
        games.flush();
        commands.insert(GamePresentationCommand.audience(game, requestId, use));
        games.flush();
        return mapper.toResponse(use);
    }

    /** Current state is derived from the original poll; replay never calls this method. */
    @Transactional
    public AudienceResponse current(PlayerPrincipal principal, UUID sessionId) {
        if (sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var now = owned.now();
        var result = currentLocked(game, now);
        reconciliation.reconcileLocked(game, now);
        games.flush();
        return result;
    }

    /** Caller holds the owned session lock and supplies its sampled server time. No lifecycle writes here. */
    AudienceResponse currentLocked(GameSession game, Instant now) {
        var saved = uses.findBySessionIdAndPlayerId(game.getId(), game.getPlayer().getId()).orElse(null);
        AudienceResponse result = null;
        if (saved != null) {
            if (saved.isTimerEnabled() != game.isTimerEnabled() || now.isBefore(saved.getUsedAt())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            var fifty = matchingFifty(game, saved.getQuestionNumber(), saved.getQuestionVersionId(), now);
            if (saved.getFiftyFiftyId() != null && (fifty == null || !saved.getFiftyFiftyId().equals(fifty.getId())
                    || !saved.getEliminatedOptionOne().equals(fifty.getEliminatedOptionOne())
                    || !saved.getEliminatedOptionTwo().equals(fifty.getEliminatedOptionTwo()))) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            result = fifty == null ? mapper.toResponse(saved) : mapper.toCurrent(saved,
                    projection.project(mapper.originalPercentages(saved), saved.getCorrectOption(), eliminatedOptions(fifty)),
                    eliminatedOptions(fifty));
        }
        return result;
    }

    private GameFiftyFiftyUse matchingFifty(GameSession game, int number, UUID version, Instant now) {
        var fifty = fifties.findBySessionIdAndPlayerId(game.getId(), game.getPlayer().getId()).orElse(null);
        if (fifty == null) return null;
        if (fifty.isTimerEnabled() != game.isTimerEnabled() || now.isBefore(fifty.getUsedAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (fifty.getQuestionNumber() != number) return null;
        if (!fifty.getQuestionVersionId().equals(version)) throw new AppException(ErrorCode.INTERNAL_ERROR);
        return fifty;
    }

    private List<String> eliminatedOptions(GameFiftyFiftyUse fifty) {
        return fifty == null ? List.of() : List.of(fifty.getEliminatedOptionOne(), fifty.getEliminatedOptionTwo());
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
