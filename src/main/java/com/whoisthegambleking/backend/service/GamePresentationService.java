package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GamePresentationMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class GamePresentationService {
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GameFiftyFiftyUseRepository fiftyFiftyUses;
    private final AudienceService audience;
    private final PhoneFriendService phone;
    private final ExpertPanelService experts;
    private final GamePresentationMapper mapper;
    private final GameReconciliationService reconciliation;
    private final Clock clock;

    public GamePresentationService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GameFiftyFiftyUseRepository fiftyFiftyUses, AudienceService audience, PhoneFriendService phone, ExpertPanelService experts,
            GamePresentationMapper mapper,
            GameReconciliationService reconciliation, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.fiftyFiftyUses = fiftyFiftyUses;
        this.audience = audience;
        this.phone = phone;
        this.experts = experts;
        this.mapper = mapper;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    @Transactional
    public GamePresentationResponse open(PlayerPrincipal principal, UUID sessionId, UUID requestId, int questionNumber) {
        return command(principal, sessionId, requestId, questionNumber, GamePresentationAction.OPEN_QUESTION);
    }

    @Transactional
    public GamePresentationResponse startAnswering(PlayerPrincipal principal, UUID sessionId, UUID requestId, int questionNumber) {
        return command(principal, sessionId, requestId, questionNumber, GamePresentationAction.START_ANSWERING);
    }

    // Successful reloads commit due lifecycle transitions under the authorized owned locks.
    @Transactional
    public GamePresentationResponse current(PlayerPrincipal principal, UUID sessionId) {
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var now = owned.now();
        checkClock(game, now);
        var use = fiftyFiftyUses.findBySessionIdAndPlayerId(sessionId, principal.playerId()).orElse(null);
        if (use != null && now.isBefore(use.getUsedAt())) throw new AppException(ErrorCode.INTERNAL_ERROR);
        var poll = audience.currentLocked(game, now);
        var suggestion = phone.currentLocked(game, now);
        var panel = experts.currentLocked(game, now);
        if (game.getPhase() == GameSessionPhase.CREATED || game.getCurrentQuestionNumber() == null) {
            return mapper.toCurrent(game, null, use, poll, suggestion, panel);
        }
        var question = question(game, game.getCurrentQuestionNumber());
        reconciliation.reconcileLocked(game, now);
        games.flush();
        return mapper.toCurrent(game, question, use, poll, suggestion, panel);
    }

    private GamePresentationResponse command(PlayerPrincipal principal, UUID sessionId, UUID requestId,
            int number, GamePresentationAction action) {
        if (requestId == null || number < 1 || number > 100) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(game.getId(), requestId);
        if (previous.isPresent()) {
            var saved = previous.get();
            if (saved.getAction() != action || saved.getQuestionNumber() != number) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            return mapper.toReceipt(saved, game, question(game, saved.getQuestionNumber()));
        }
        if (game.getActivePlayerId() == null) throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        var now = owned.now();
        checkClock(game, now);
        reconciliation.reconcileLocked(game, now);
        if (game.getActivePlayerId() == null) throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        if (game.getPhase() == GameSessionPhase.CREATED) {
            if (action != GamePresentationAction.OPEN_QUESTION || number != 1) {
                throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
            }
            game.present(1, now, now.plusSeconds(game.getRuleSet().getPresentationSeconds()));
        } else if (game.getPhase() == GameSessionPhase.BETWEEN_QUESTIONS) {
            if (action != GamePresentationAction.OPEN_QUESTION || number != game.getCurrentQuestionNumber() + 1) {
                throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
            }
            game.present(number, now, now.plusSeconds(game.getRuleSet().getPresentationSeconds()));
        } else if (game.getCurrentQuestionNumber() != number) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var question = question(game, number);
        if (action == GamePresentationAction.START_ANSWERING && game.getPhase() == GameSessionPhase.PRESENTING) {
            activate(game, question, now);
        }
        var saved = new GamePresentationCommand(game, requestId, action, now);
        commands.insert(saved);
        games.flush();
        return mapper.toReceipt(saved, game, question);
    }

    private OwnedGame lockOwned(PlayerPrincipal principal, UUID sessionId) {
        if (sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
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

    private GameCurrentQuestion question(GameSession game, int number) {
        return games.findQuestionByNumberAndPlayerId(game.getId(), game.getPlayer().getId(), number)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
    }

    private void activate(GameSession game, GameCurrentQuestion question, Instant start) {
        var tier = game.getRuleSet().getTiers().stream().filter(t -> t.getTier() == question.tier()).findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        game.startAnswering(start, game.isTimerEnabled() ? start.plusSeconds(tier.getAnswerSeconds()) : null);
    }

    private record OwnedGame(GameSession game, Instant now) {}

    private void checkClock(GameSession game, Instant now) {
        Instant latest = game.getAnswerStartedAt() != null ? game.getAnswerStartedAt()
                : game.getPresentedAt() != null ? game.getPresentedAt() : game.getCreatedAt();
        if (game.getLastAnsweredAt() != null && game.getLastAnsweredAt().isAfter(latest)) latest = game.getLastAnsweredAt();
        if (now.isBefore(latest)) throw new AppException(ErrorCode.INTERNAL_ERROR);
    }
}
