package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.GameRuleRepository;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.repository.QuestionSelectionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

/** Internal selection for an explicit immutable rule version; does not create a game. */
@Service
public class QuestionSelectionService {
    private final GameRuleRepository rules;
    private final QuestionSelectionRepository candidates;
    private final QuestionSelectionPlanner planner;

    public QuestionSelectionService(GameRuleRepository rules, QuestionSelectionRepository candidates,
                                    QuestionSelectionPlanner planner) {
        this.rules = rules;
        this.candidates = candidates;
        this.planner = planner;
    }

    @Transactional(readOnly = true)
    public List<QuestionSelectionCandidate> select(UUID ruleSetId) {
        if (ruleSetId == null) throw new AppException(ErrorCode.INVALID_REQUEST);
        var rule = rules.findById(ruleSetId).orElseThrow(() -> new AppException(ErrorCode.GAME_RULE_NOT_FOUND));
        var tiers = rule.getTiers();
        if (tiers.size() != 3) throw new AppException(ErrorCode.INTERNAL_ERROR);
        var counts = tiers.stream().map(tier -> tier.getQuestionCount()).toList();
        if (counts.stream().mapToInt(Integer::intValue).sum() != rule.getQuestionCount()) {
            throw new AppException(ErrorCode.INTERNAL_ERROR);
        }
        // The extra row is intentional: the planner rejects overflow instead of selecting a truncated pool.
        var pool = candidates.findCurrentActiveCandidates(QuestionSelectionPlanner.MAX_CANDIDATES);
        return planner.select(pool, counts, rule.getMaxPerSubcategory());
    }
}
