package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.GameSessionPhase;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.time.Instant;

/** Pure next-event policy. Caller samples server Clock after locking the saved session. */
@Service
public class GameTimingService {
    private static final Decision NONE = new Decision(Action.NONE, null);

    public Decision decide(GameSession game, Instant now) {
        if (game == null || now == null || game.getPhase() == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        if (game.getActivePlayerId() == null || game.getPhase() == GameSessionPhase.FINISHED) return NONE;
        checkClock(game, now);
        return switch (game.getPhase()) {
            case CREATED, FINISHED -> NONE;
            // Activate first at the saved end; caller then re-evaluates with the SAME now after activation.
            case PRESENTING -> whenDue(Action.START_ANSWERING, game.getPresentationExpiresAt(), now);
            case QUESTION_ACTIVE -> game.isTimerEnabled() ? whenDue(Action.TIMEOUT, game.getExpiresAt(), now) : NONE;
            case BETWEEN_QUESTIONS -> {
                var rules = game.getRuleSet();
                if (game.getLastAnsweredAt() == null || rules == null || rules.getInactivitySeconds() < 1) {
                    throw new AppException(ErrorCode.INTERNAL_ERROR);
                }
                yield whenDue(Action.INACTIVITY, game.getLastAnsweredAt().plusSeconds(rules.getInactivitySeconds()), now);
            }
        };
    }

    private Decision whenDue(Action action, Instant deadline, Instant now) {
        if (deadline == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        return now.isBefore(deadline) ? NONE : new Decision(action, deadline);
    }

    private void checkClock(GameSession game, Instant now) {
        Instant latest = game.getCreatedAt();
        if (latest == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        for (Instant time : new Instant[]{game.getPresentedAt(), game.getAnswerStartedAt(), game.getLastAnsweredAt()}) {
            if (time != null && time.isAfter(latest)) latest = time;
        }
        if (now.isBefore(latest)) throw new AppException(ErrorCode.INTERNAL_ERROR);
    }

    public enum Action { NONE, START_ANSWERING, TIMEOUT, INACTIVITY }

    /** Business decision only; no persisted identifier, response mapping or payout. */
    public record Decision(Action action, Instant effectiveAt) {}
}
