package com.whoisthegambleking.backend.dto.response;

import com.whoisthegambleking.backend.enums.GameLifeline;
import com.whoisthegambleking.backend.enums.GameScoreBasis;
import java.util.List;

public record PlayerGameRulesResponse(GameRuleResponse rules, PayoutRules payouts, List<LifelineRule> lifelines) {
    public record PayoutRules(GameScoreBasis correctAnswer, GameScoreBasis wrongAnswer, GameScoreBasis timeout,
                              GameScoreBasis stop, GameScoreBasis abandon, GameScoreBasis inactivity) {}
    public record LifelineRule(GameLifeline type, int maxUses, int unlockQuestionNumber,
                               int timedExtensionSeconds, int advisorCount) {}
}
