package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameAnswerOutcome;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameAnswerRepository;
import com.whoisthegambleking.backend.repository.GameSessionRepository;
import com.whoisthegambleking.backend.repository.LoginIdentityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** Internal lifecycle writes. Callers supply trusted ownership IDs, never unverified HTTP input. */
@Service
public class GameReconciliationService {
    private final LoginIdentityRepository players;
    private final GameSessionRepository games;
    private final GameAnswerRepository answers;
    private final GameTimingService timing;
    private final GameScoringService scoring;
    private final Clock clock;

    public GameReconciliationService(LoginIdentityRepository players, GameSessionRepository games,
            GameAnswerRepository answers, GameTimingService timing, GameScoringService scoring, Clock clock) {
        this.players = players;
        this.games = games;
        this.answers = answers;
        this.timing = timing;
        this.scoring = scoring;
        this.clock = clock;
    }

    @Transactional
    public void reconcile(UUID playerId, UUID sessionId) {
        if (playerId == null || sessionId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        players.lockCurrentPlayer(playerId)
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_NOT_FOUND));
        var game = games.lockCurrentByIdAndPlayerId(sessionId, playerId)
                .orElseThrow(() -> new AppException(ErrorCode.GAME_SESSION_NOT_FOUND));
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        reconcileState(game, now);
        games.flush();
    }

    /** Caller has authorized and refresh-locked this managed root, and sampled Clock after waits. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reconcileLocked(GameSession game, Instant now) {
        reconcileState(game, now);
    }

    /** Submit uses activation only: an expired answer must reject without storing a timeout. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void activatePresentationIfDue(GameSession game, Instant now) {
        activateDue(game, now);
    }

    private void activateDue(GameSession game, Instant now) {
        var decision = timing.decide(game, now);
        if (decision.action() == GameTimingService.Action.START_ANSWERING) {
            activate(game, decision.effectiveAt());
        }
    }

    private void reconcileState(GameSession game, Instant now) {
        activateDue(game, now);
        var decision = timing.decide(game, now);
        switch (decision.action()) {
            case NONE -> { }
            case TIMEOUT -> timeout(game, decision.effectiveAt(), now);
            case INACTIVITY -> {
                if (!decision.effectiveAt().equals(game.getInactivityExpiresAt())) {
                    throw new AppException(ErrorCode.INTERNAL_ERROR);
                }
                game.finishInactivity(decision.effectiveAt());
            }
            case START_ANSWERING -> throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private void activate(GameSession game, Instant start) {
        var question = games.findQuestionByNumberAndPlayerId(game.getId(), game.getPlayer().getId(), game.getCurrentQuestionNumber())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var tier = game.getRuleSet().getTiers().stream().filter(t -> t.getTier() == question.tier()).findFirst()
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        game.startAnswering(start, game.isTimerEnabled() ? start.plusSeconds(tier.getAnswerSeconds()) : null);
    }

    private void timeout(GameSession game, Instant deadline, Instant now) {
        int number = game.getCurrentQuestionNumber();
        var key = games.findCurrentAnswerKeyByIdAndPlayerId(game.getId(), game.getPlayer().getId())
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR));
        var score = scoring.calculate(game.getRuleSet(), number, false);
        var answer = new GameAnswer(game, null, key.correctOption(), GameAnswerOutcome.TIMEOUT,
                score.score(), score.guaranteedScore(), false, deadline, now);
        answers.insert(answer);
        game.applyAnswer(answer);
    }
}
