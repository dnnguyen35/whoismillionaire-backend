package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.response.ApiResponse.ValidationDetail;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class GameRuleValidationService {
    public static final int MAX_QUESTIONS = 100;

    public void validate(GameRuleRequest rules) {
        if (rules == null) throw invalid("rules", "Rules are required");
        if (rules.levels() == null || rules.levels().isEmpty() || rules.levels().size() > MAX_QUESTIONS) {
            throw invalid("levels", "Provide between 1 and 100 ordered score levels");
        }
        if (rules.tiers() == null || rules.tiers().size() != 3) {
            throw invalid("tiers", "Provide quotas for catalog tiers 1, 2 and 3 in that order");
        }
        int questionCount = 0;
        for (int index = 0; index < rules.tiers().size(); index++) {
            var tier = rules.tiers().get(index);
            String field = "tiers[" + index + "]";
            if (tier == null) throw invalid(field, "Tier configuration is required");
            requireRange(tier.questionCount(), 0, MAX_QUESTIONS, field + ".questionCount");
            requireRange(tier.answerSeconds(), 1, 3600, field + ".answerSeconds");
            questionCount += tier.questionCount();
        }
        if (questionCount != rules.levels().size()) {
            throw invalid("tiers", "Tier quotas must sum to the number of score levels");
        }
        long previousScore = 0;
        for (int index = 0; index < rules.levels().size(); index++) {
            var level = rules.levels().get(index);
            String field = "levels[" + index + "]";
            if (level == null) throw invalid(field, "Score level is required");
            if (level.score() == null || level.score() <= previousScore) {
                throw invalid(field + ".score", "Total scores must be positive and strictly increasing");
            }
            if (level.guaranteed() == null) throw invalid(field + ".guaranteed", "Guaranteed flag is required");
            previousScore = level.score();
        }
        requireRange(rules.presentationSeconds(), 1, 300, "presentationSeconds");
        requireRange(rules.inactivitySeconds(), 1, 604800, "inactivitySeconds");
        requireRange(rules.maxPerSubcategory(), 1, MAX_QUESTIONS, "maxPerSubcategory");
        if (rules.timedAllowed() == null || rules.untimedAllowed() == null || rules.defaultTimerEnabled() == null) {
            throw invalid("timing", "Supported timing options and the default are required");
        }
        if (!rules.timedAllowed() && !rules.untimedAllowed()) {
            throw invalid("timing", "At least one timing option must be supported");
        }
        if (rules.defaultTimerEnabled() ? !rules.timedAllowed() : !rules.untimedAllowed()) {
            throw invalid("defaultTimerEnabled", "Default timing must be a supported option");
        }
    }

    private void requireRange(Integer value, int min, int max, String field) {
        if (value == null || value < min || value > max) {
            throw invalid(field, "Value must be between " + min + " and " + max);
        }
    }

    private AppException invalid(String field, String message) {
        return new AppException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.getMessage(),
                List.of(new ValidationDetail(field, message)));
    }
}
