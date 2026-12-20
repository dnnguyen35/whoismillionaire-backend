package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Pure abandonment policy. Caller authorizes, locks and reconciles before applying a non-winning exit. */
@Service
public class GameAbandonmentService {
    private final GameTimingService timing;

    public GameAbandonmentService(GameTimingService timing) { this.timing = timing; }

    public Result calculate(GameSession game, Instant now) {
        if (game == null || now == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        if (game.getPhase() == GameSessionPhase.FINISHED || game.getActivePlayerId() == null) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var event = timing.decide(game, now);
        if (game.getPhase() == GameSessionPhase.BETWEEN_QUESTIONS
                && !game.getLastAnsweredAt().plusSeconds(game.getRuleSet().getInactivitySeconds())
                        .equals(game.getInactivityExpiresAt())) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        if (event.action() != GameTimingService.Action.NONE) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        return new Result(game.getGuaranteedScore(), game.getGuaranteedScore(), now.truncatedTo(ChronoUnit.MICROS));
    }

    /** Payout for ABANDON only; the later command service persists ABANDONED and releases ownership, never a win. */
    public record Result(long score, long guaranteedScore, Instant finishedAt) {}
}
