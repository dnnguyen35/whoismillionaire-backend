package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.AccountStatus;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.enums.GamePresentationAction;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.GameAnswerMapper;
import com.whoisthegambleking.backend.repository.AuthSessionRepository;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameFiftyFiftyUseRepository;
import com.whoisthegambleking.backend.repository.GameAudienceUseRepository;
import com.whoisthegambleking.backend.repository.GamePresentationCommandRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.RefreshTokenRepository;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

@Service
public class GameAnswerService {
    private static final Set<String> OPTIONS = Set.of("A", "B", "C", "D");
    private final CurrentIdentityService identities;
    private final AuthSessionRepository families;
    private final RefreshTokenRepository credentials;
    private final GameSessionRepository games;
    private final GamePresentationCommandRepository commands;
    private final GameAnswerRepository answers;
    private final GameFiftyFiftyUseRepository fiftyFiftyUses;
    private final GameAudienceUseRepository audienceUses;
    private final GameScoringService scoring;
    private final GameAnswerMapper mapper;
    private final GameReconciliationService reconciliation;
    private final Clock clock;

    public GameAnswerService(CurrentIdentityService identities, AuthSessionRepository families,
            RefreshTokenRepository credentials, GameSessionRepository games, GamePresentationCommandRepository commands,
            GameAnswerRepository answers, GameFiftyFiftyUseRepository fiftyFiftyUses, GameAudienceUseRepository audienceUses,
            GameScoringService scoring, GameAnswerMapper mapper,
            GameReconciliationService reconciliation, Clock clock) {
        this.identities = identities;
        this.families = families;
        this.credentials = credentials;
        this.games = games;
        this.commands = commands;
        this.answers = answers;
        this.fiftyFiftyUses = fiftyFiftyUses;
        this.audienceUses = audienceUses;
        this.scoring = scoring;
        this.mapper = mapper;
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    @Transactional
    public GameAnswerResponse submit(PlayerPrincipal principal, UUID sessionId, UUID requestId, int number, String option) {
        if (sessionId == null || requestId == null || number < 1 || number > 100 || option == null || !OPTIONS.contains(option)) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        var previous = commands.findBySessionIdAndRequestId(sessionId, requestId);
        if (previous.isPresent()) {
            var saved = previous.get();
            if (saved.getAction() != GamePresentationAction.SUBMIT_ANSWER || saved.getQuestionNumber() != number
                    || !option.equals(saved.getSelectedOption())) {
                throw new AppException(ErrorCode.REQUEST_ID_CONFLICT);
            }
            var answer = answers.findBySessionIdAndQuestionNumberAndPlayerId(sessionId, number, principal.playerId())
                    .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
            if (!answer.getId().equals(saved.getAnswerId()) || answer.isTimerEnabled() != game.isTimerEnabled()) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            return mapper.toResponse(answer, key(game, number));
        }

        if (game.getActivePlayerId() == null || !Integer.valueOf(number).equals(game.getCurrentQuestionNumber())
                || (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE && game.getPhase() != GameSessionPhase.PRESENTING)) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var now = owned.now();
        checkClock(game, now);
        reconciliation.activatePresentationIfDue(game, now);
        if (game.getPhase() != GameSessionPhase.QUESTION_ACTIVE) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        if (game.isTimerEnabled() && !now.isBefore(game.getExpiresAt())) {
            // Rejected commands commit no timeout or partial activation; successful reloads reconcile.
            throw new AppException(ErrorCode.GAME_ANSWER_EXPIRED);
        }
        if (answers.findBySessionIdAndQuestionNumberAndPlayerId(sessionId, number, principal.playerId()).isPresent()) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var key = key(game, number);
        var phone = commands.findPhoneFriendBySessionId(sessionId);
        if (phone.isPresent() && Integer.valueOf(number).equals(phone.get().getQuestionNumber())
                && (now.isBefore(phone.get().getRecordedAt())
                    || !Boolean.valueOf(game.isTimerEnabled()).equals(phone.get().getTimerEnabled()))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var experts = commands.findExpertPanelBySessionId(sessionId);
        if (experts.isPresent() && Integer.valueOf(number).equals(experts.get().getQuestionNumber())
                && (now.isBefore(experts.get().getRecordedAt())
                    || !Boolean.valueOf(game.isTimerEnabled()).equals(experts.get().getTimerEnabled()))) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        var audience = audienceUses.findBySessionIdAndPlayerId(sessionId, principal.playerId());
        if (audience.isPresent() && audience.get().getQuestionNumber() == number) {
            var use = audience.get();
            if (!use.getQuestionVersionId().equals(key.questionVersionId())
                    || use.isTimerEnabled() != game.isTimerEnabled() || now.isBefore(use.getUsedAt())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
        }
        var used = fiftyFiftyUses.findBySessionIdAndPlayerId(sessionId, principal.playerId());
        if (used.isPresent() && used.get().getQuestionNumber() == number) {
            var use = used.get();
            if (!use.getQuestionVersionId().equals(key.questionVersionId())
                    || use.isTimerEnabled() != game.isTimerEnabled() || now.isBefore(use.getUsedAt())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
            if (option.equals(use.getEliminatedOptionOne()) || option.equals(use.getEliminatedOptionTwo())) {
                throw new AppException(ErrorCode.GAME_OPTION_ELIMINATED);
            }
        }
        boolean correct = option.equals(key.correctOption());
        var score = scoring.calculate(game.getRuleSet(), number, correct);
        var answer = new GameAnswer(game, option, key.correctOption(),
                correct ? GameAnswerOutcome.CORRECT : GameAnswerOutcome.WRONG,
                score.score(), score.guaranteedScore(), score.won(), now);
        answers.insert(answer);
        game.applyAnswer(answer);
        games.flush();
        commands.insert(new GamePresentationCommand(game, requestId, answer));
        games.flush();
        return mapper.toResponse(answer, key);
    }

    // Reconcile before revealing only a persisted final answer; a missing result rolls back all changes.
    @Transactional
    public GameAnswerResponse result(PlayerPrincipal principal, UUID sessionId, int number) {
        if (sessionId == null || number < 1 || number > 100) throw new AppException(ErrorCode.INVALID_REQUEST);
        var owned = lockOwned(principal, sessionId);
        var game = owned.game();
        reconciliation.reconcileLocked(game, owned.now());
        var answer = answers.findBySessionIdAndQuestionNumberAndPlayerId(sessionId, number, principal.playerId())
                .orElseThrow(() -> new AppException(ErrorCode.GAME_ANSWER_NOT_FOUND));
        games.flush();
        return mapper.toResponse(answer, key(game, number));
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

    private GameAnswerKey key(GameSession game, int number) {
        return games.findAnswerKeyByNumberAndPlayerId(game.getId(), game.getPlayer().getId(), number)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
    }

    private void checkClock(GameSession game, Instant now) {
        Instant latest = game.getAnswerStartedAt() != null ? game.getAnswerStartedAt() : game.getPresentedAt();
        if (game.getLastAnsweredAt() != null && game.getLastAnsweredAt().isAfter(latest)) latest = game.getLastAnsweredAt();
        if (now.isBefore(latest)) throw new AppException(ErrorCode.INTERNAL_ERROR);
    }

    private record OwnedGame(GameSession game, Instant now) {}
}
