package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Pure voluntary-stop policy. Caller authorizes, locks and reconciles before applying a non-winning exit. */
@Service
public class GameStoppingService {
    private final GameTimingService timing;

    public GameStoppingService(GameTimingService timing) { this.timing = timing; }

    public Result calculate(GameSession game, Instant now) {
        if (game == null || now == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        if (!game.getPhase().allowsStop() || game.getActivePlayerId() == null) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        var event = timing.decide(game, now);
        if (game.getPhase() == GameSessionPhase.BETWEEN_QUESTIONS) {
            var expectedDeadline = game.getLastAnsweredAt().plusSeconds(game.getRuleSet().getInactivitySeconds());
            if (!expectedDeadline.equals(game.getInactivityExpiresAt())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR);
            }
        }
        if (event.action() != GameTimingService.Action.NONE) {
            throw new AppException(ErrorCode.GAME_SESSION_STATE_CONFLICT);
        }
        return new Result(game.getScore(), game.getGuaranteedScore(), now.truncatedTo(ChronoUnit.MICROS));
    }

    /** Payout for STOP only; the later command service persists STOPPED, releases ownership and never awards a win. */
    public record Result(long score, long guaranteedScore, Instant finishedAt) {}
}
