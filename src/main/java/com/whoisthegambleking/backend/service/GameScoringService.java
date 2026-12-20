package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;

/** Internal policy: the answer service authorizes and determines correctness before calling. */
@Service
public class GameScoringService {
    // Caller loads the saved immutable rule and its levels inside the answer transaction.
    public Result calculate(GameRuleSet rules, int questionNumber, boolean correct) {
        if (rules == null) throw new AppException(ErrorCode.INTERNAL_ERROR);
        if (questionNumber < 1 || questionNumber > rules.getQuestionCount()) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        var levels = rules.getLevels();
        if (levels.size() != rules.getQuestionCount()) throw new AppException(ErrorCode.INTERNAL_ERROR);

        int reachedQuestion = correct ? questionNumber : questionNumber - 1;
        long guaranteedScore = 0;
        for (int index = 0; index < questionNumber; index++) {
            var level = levels.get(index);
            if (level.getQuestionNumber() != index + 1) throw new AppException(ErrorCode.INTERNAL_ERROR);
            if (level.isGuaranteed() && level.getQuestionNumber() <= reachedQuestion) {
                guaranteedScore = level.getScore();
            }
        }
        if (!correct) return new Result(guaranteedScore, guaranteedScore, true, false);

        boolean won = questionNumber == rules.getQuestionCount();
        return new Result(levels.get(questionNumber - 1).getScore(), guaranteedScore, won, won);
    }

    /** Calculated business value; no persistence, HTTP contract or client-supplied score. */
    public record Result(long score, long guaranteedScore, boolean finished, boolean won) {}
}
